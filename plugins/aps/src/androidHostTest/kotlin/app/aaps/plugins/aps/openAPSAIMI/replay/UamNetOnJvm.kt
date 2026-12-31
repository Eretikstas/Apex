package app.aaps.plugins.aps.openAPSAIMI.replay

/**
 * The UAM model, run on a plain JVM.
 *
 * On a phone the dose of the model comes from `modelUAM.tflite` through TensorFlow Lite, which is an
 * Android library: a host test cannot call it, so in a replay the model answers zero and the tick
 * runs without the part that decides most of its insulin. This class reads the same file and does
 * the same arithmetic in Kotlin, so a replay can meet the dose the phone would give.
 *
 * It reads the file itself rather than carrying numbers copied out of it: if the model is ever
 * retrained, the bench follows it. The shape it accepts is the shape this model has - a Keras
 * normalization, a few fully connected layers, and a PReLU at the end - and anything else makes it
 * fail loudly instead of guessing.
 *
 * [UamNetOnJvmTest] holds it to the 67 vectors captured from a real Android run.
 */
internal class UamNetOnJvm(model: ByteArray) {

    private val layers: List<Layer>
    private val mean: FloatArray
    private val invStd: FloatArray
    private val preluAlpha: Float
    private val inputCount: Int

    private class Layer(val weights: FloatArray, val bias: FloatArray, val relu: Boolean) {

        val units = bias.size
        val inputs = weights.size / bias.size
    }

    init {
        val f = FlatBuffer(model)
        val root = f.root()
        val buffers = f.tables(root, FIELD_BUFFERS)
        val subGraph = f.tables(root, FIELD_SUBGRAPHS).firstOrNull() ?: error("the model has no subgraph")
        val tensors = f.tables(subGraph, FIELD_TENSORS)
        val opCodes = f.tables(root, FIELD_OPERATOR_CODES).map { f.int(it, FIELD_BUILTIN_CODE) ?: 0 }

        fun floatsOf(tensorIndex: Int): FloatArray {
            val tensor = tensors.getOrNull(tensorIndex) ?: error("no tensor $tensorIndex")
            val bufferIndex = f.int(tensor, FIELD_TENSOR_BUFFER) ?: 0
            val bytes = f.bytes(buffers[bufferIndex], FIELD_BUFFER_DATA)
            require(bytes.isNotEmpty()) { "tensor $tensorIndex carries no numbers" }
            return FloatArray(bytes.size / 4) { i ->
                var bits = 0
                for (b in 3 downTo 0) bits = (bits shl 8) or (bytes[i * 4 + b].toInt() and 0xFF)
                Float.fromBits(bits)
            }
        }

        var normMean: FloatArray? = null
        var normInvStd: FloatArray? = null
        var alpha: Float? = null
        val built = mutableListOf<Layer>()
        for (op in f.tables(subGraph, FIELD_OPERATORS)) {
            val code = opCodes.getOrElse(f.int(op, FIELD_OPCODE_INDEX) ?: 0) { -1 }
            val inputs = f.ints(op, FIELD_OP_INPUTS)
            when (code) {
                OP_SUB                -> normMean = floatsOf(inputs[1])
                OP_MUL                -> normInvStd = floatsOf(inputs[1])
                OP_FULLY_CONNECTED    -> {
                    val options = f.table(op, FIELD_BUILTIN_OPTIONS)
                    val activation = options?.let { f.byte(it, FIELD_FUSED_ACTIVATION) } ?: 0
                    require(activation == ACTIVATION_NONE || activation == ACTIVATION_RELU) {
                        "this bench knows no activation $activation"
                    }
                    built += Layer(floatsOf(inputs[1]), floatsOf(inputs[2]), activation == ACTIVATION_RELU)
                }

                OP_PRELU              -> alpha = floatsOf(inputs[1])[0]
                else                  -> error("this bench knows no operator $code in the UAM model")
            }
        }
        require(built.isNotEmpty()) { "the model has no fully connected layer" }
        mean = normMean ?: error("the model has no normalization mean")
        invStd = normInvStd ?: error("the model has no normalization scale")
        preluAlpha = alpha ?: 0f
        layers = built
        inputCount = built.first().inputs
        require(mean.size == inputCount && invStd.size == inputCount) { "normalization does not match the first layer" }
    }

    /** The dose word the model gives for these inputs, in the order the tick feeds them. */
    fun predict(inputs: FloatArray): Float {
        require(inputs.size == inputCount) { "the model takes $inputCount numbers, not ${inputs.size}" }
        var values = FloatArray(inputCount) { i -> (inputs[i] - mean[i]) * invStd[i] }
        for (layer in layers) {
            val next = FloatArray(layer.units)
            for (unit in 0 until layer.units) {
                var sum = layer.bias[unit]
                val row = unit * layer.inputs
                for (i in values.indices) sum += layer.weights[row + i] * values[i]
                next[unit] = if (layer.relu && sum < 0f) 0f else sum
            }
            values = next
        }
        val out = values[0]
        return if (out >= 0f) out else preluAlpha * out
    }

    /** Just enough FlatBuffers to walk a TensorFlow Lite model: tables, vectors and bytes. */
    private class FlatBuffer(private val data: ByteArray) {

        private fun u8(at: Int) = data[at].toInt() and 0xFF
        private fun u16(at: Int) = u8(at) or (u8(at + 1) shl 8)
        private fun i32(at: Int) = u8(at) or (u8(at + 1) shl 8) or (u8(at + 2) shl 16) or (u8(at + 3) shl 24)

        fun root(): Int = i32(0)

        private fun fieldAt(table: Int, field: Int): Int? {
            val vTable = table - i32(table)
            val size = u16(vTable)
            val slot = 4 + 2 * field
            if (slot >= size) return null
            val offset = u16(vTable + slot)
            return if (offset == 0) null else table + offset
        }

        fun table(at: Int, field: Int): Int? = fieldAt(at, field)?.let { it + i32(it) }

        fun int(at: Int, field: Int): Int? = fieldAt(at, field)?.let { i32(it) }

        fun byte(at: Int, field: Int): Int? = fieldAt(at, field)?.let { data[it].toInt() }

        private fun vector(at: Int, field: Int): IntArray {
            val pointer = fieldAt(at, field) ?: return IntArray(0)
            val start = pointer + i32(pointer)
            val count = i32(start)
            return IntArray(count) { start + 4 + 4 * it }
        }

        fun ints(at: Int, field: Int): IntArray {
            val slots = vector(at, field)
            return IntArray(slots.size) { i32(slots[it]) }
        }

        fun tables(at: Int, field: Int): List<Int> = vector(at, field).map { it + i32(it) }

        fun bytes(at: Int, field: Int): ByteArray {
            val pointer = fieldAt(at, field) ?: return ByteArray(0)
            val start = pointer + i32(pointer)
            val count = i32(start)
            return data.copyOfRange(start + 4, start + 4 + count)
        }
    }

    private companion object {

        // Field numbers of the TensorFlow Lite schema, as the model file is written.
        const val FIELD_OPERATOR_CODES = 1
        const val FIELD_SUBGRAPHS = 2
        const val FIELD_BUFFERS = 4
        const val FIELD_TENSORS = 0
        const val FIELD_OPERATORS = 3
        const val FIELD_TENSOR_BUFFER = 2
        const val FIELD_BUFFER_DATA = 0
        const val FIELD_BUILTIN_CODE = 3
        const val FIELD_OPCODE_INDEX = 0
        const val FIELD_OP_INPUTS = 1
        const val FIELD_BUILTIN_OPTIONS = 4
        const val FIELD_FUSED_ACTIVATION = 0

        const val OP_FULLY_CONNECTED = 9
        const val OP_MUL = 18
        const val OP_SUB = 41
        const val OP_PRELU = 54

        const val ACTIVATION_NONE = 0
        const val ACTIVATION_RELU = 1
    }
}
