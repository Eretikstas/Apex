package app.aaps.ui.compose.overview.ring

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.aaps.core.interfaces.overview.graph.BgInfoData
import app.aaps.core.interfaces.overview.graph.BgRange
import app.aaps.core.ui.compose.AapsSpacing
import app.aaps.core.ui.compose.AapsTheme
import app.aaps.core.ui.compose.LocalDateUtil
import app.aaps.core.ui.compose.LocalProfileUtil
import app.aaps.core.ui.compose.LocalRingLook
import app.aaps.core.ui.compose.stringResource
import app.aaps.ui.UiStrings
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

private val CORNER_TILE_WIDTH = 108.dp

/** The band of the dial and the hour labels, as parts of the half width of the dial. */
private const val INNER = 0.52f
private const val OUTER = 0.76f
private const val LABELS = 0.87f

@Composable
private fun BgRange.color(): Color = when (this) {
    BgRange.HIGH     -> AapsTheme.generalColors.bgHigh
    BgRange.IN_RANGE -> AapsTheme.generalColors.bgInRange
    BgRange.LOW      -> AapsTheme.generalColors.bgLow
}

/**
 * The "Часы" card (user 13.12): today's glucose around a 24 hour dial (midnight at the top, clockwise; further out is
 * higher), the two dashed circles are 3.9 and 10.0 mmol/L, the white hand is now and the dots after it the loop
 * prediction. Glucose, arrow, delta, age and the expected glucose in the middle; four status tiles in the corners.
 * A tap on an hour calls [onHour]. It only reads.
 */
@Composable
internal fun RingClockHero(
    bgInfo: BgInfoData?,
    timeAgo: String,
    unitLabel: String,
    eventualText: String?,
    points: List<ClockPoint>,
    prediction: List<ClockPoint>,
    nowMinute: Int,
    onHour: (Int) -> Unit,
    topStart: @Composable () -> Unit,
    topEnd: @Composable () -> Unit,
    bottomStart: @Composable () -> Unit,
    bottomEnd: @Composable () -> Unit,
) {
    val look = LocalRingLook.current
    val low = AapsTheme.generalColors.bgLow
    val inRange = AapsTheme.generalColors.bgInRange
    val high = AapsTheme.generalColors.bgHigh
    val predictionColor = MaterialTheme.colorScheme.primary
    val band = look.tile
    val measurer = rememberTextMeasurer()
    val labelStyle = TextStyle(color = look.textDim, fontSize = 11.sp)
    GlassCard {
        Box(modifier = Modifier.fillMaxWidth().aspectRatio(1f)) {
            Canvas(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) {
                        detectTapGestures { p -> onHour(RingClockLogic.hourAt(p.x, p.y, size.width / 2f, size.height / 2f)) }
                    }
            ) {
                val c = Offset(size.width / 2f, size.height / 2f)
                val half = min(size.width, size.height) / 2f
                val inner = half * INNER
                val outer = half * OUTER
                // The band and the 3.9 / 10.0 circles.
                drawCircle(band, radius = (inner + outer) / 2f, center = c, style = Stroke(outer - inner))
                val dash = PathEffect.dashPathEffect(floatArrayOf(6f, 8f))
                drawCircle(low.copy(alpha = 0.6f), RingClockLogic.radius(RingLogic.LOW_MGDL, inner, outer), c, style = Stroke(2f, pathEffect = dash))
                drawCircle(high.copy(alpha = 0.6f), RingClockLogic.radius(RingLogic.HIGH_MGDL, inner, outer), c, style = Stroke(2f, pathEffect = dash))
                // Hour labels every 6 hours: the corners belong to the status tiles.
                for (h in 0 until 24 step 6) {
                    val layout = measurer.measure(h.toString(), labelStyle)
                    val o = polar(c, half * LABELS, h * 60.0)
                    drawText(layout, topLeft = Offset(o.x - layout.size.width / 2f, o.y - layout.size.height / 2f))
                }
                // Today's glucose: a line between readings close in time, colored by range.
                val width = 3.dp.toPx()
                for (i in 1 until points.size) {
                    val a = points[i - 1]
                    val b = points[i]
                    if (b.minuteOfDay - a.minuteOfDay > GAP_MINUTES) continue
                    val color = when {
                        b.mgdl < RingLogic.LOW_MGDL  -> low
                        b.mgdl > RingLogic.HIGH_MGDL -> high
                        else                         -> inRange
                    }
                    drawLine(
                        color,
                        polar(c, RingClockLogic.radius(a.mgdl, inner, outer), a.minuteOfDay.toDouble()),
                        polar(c, RingClockLogic.radius(b.mgdl, inner, outer), b.minuteOfDay.toDouble()),
                        strokeWidth = width, cap = StrokeCap.Round
                    )
                }
                // The prediction as dots after now.
                prediction.forEach { p ->
                    if (p.minuteOfDay < RingClockLogic.MINUTES_PER_DAY)
                        drawCircle(predictionColor, 1.8.dp.toPx(), polar(c, RingClockLogic.radius(p.mgdl, inner, outer), p.minuteOfDay.toDouble()))
                }
                // The hand: now.
                drawLine(
                    look.text,
                    polar(c, inner - 6.dp.toPx(), nowMinute.toDouble()),
                    polar(c, outer + 4.dp.toPx(), nowMinute.toDouble()),
                    strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round
                )
            }
            Column(modifier = Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = bgInfo?.bgText ?: "—",
                        style = MaterialTheme.typography.displayMedium,
                        fontWeight = FontWeight.Light,
                        color = bgInfo?.bgRange?.color() ?: look.text,
                        textDecoration = if (bgInfo?.isOutdated == true) TextDecoration.LineThrough else null
                    )
                    bgInfo?.trendArrow?.symbol?.let { Text(it, style = MaterialTheme.typography.headlineSmall, color = bgInfo.bgRange.color()) }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(AapsSpacing.small)) {
                    Text(unitLabel, style = MaterialTheme.typography.labelMedium, color = look.textDim)
                    bgInfo?.deltaText?.let { Text(it, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold, color = look.text) }
                    if (timeAgo.isNotBlank()) Text(timeAgo, style = MaterialTheme.typography.labelMedium, color = look.textDim)
                }
                eventualText?.let { Text(stringResource(UiStrings.ring_eventual, it), style = MaterialTheme.typography.labelMedium, color = predictionColor) }
            }
            Corner(Alignment.TopStart, topStart)
            Corner(Alignment.TopEnd, topEnd)
            Corner(Alignment.BottomStart, bottomStart)
            Corner(Alignment.BottomEnd, bottomEnd)
        }
    }
}

@Composable
private fun BoxScope.Corner(alignment: Alignment, content: @Composable () -> Unit) {
    Box(modifier = Modifier.align(alignment).width(CORNER_TILE_WIDTH)) { content() }
}

/** What happened in the tapped hour: glucose low and high, bolus, SMB and carbs. */
@Composable
internal fun RingClockHourCard(summary: ClockHourSummary?, onClose: () -> Unit) {
    val look = LocalRingLook.current
    val dateUtil = LocalDateUtil.current
    val profileUtil = LocalProfileUtil.current
    if (summary == null) {
        Text(stringResource(UiStrings.ring_clock_tap_hint), style = MaterialTheme.typography.labelSmall, color = look.textDim, modifier = Modifier.fillMaxWidth())
        return
    }
    GlassCard(modifier = Modifier.pointerInput(summary.hour) { detectTapGestures { onClose() } }) {
        Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(AapsSpacing.small)) {
            Text(
                stringResource(UiStrings.ring_clock_hour_title, dateUtil.timeString(summary.start), dateUtil.timeString(summary.end)),
                style = MaterialTheme.typography.labelLarge
            )
            val lowText = summary.minMgdl?.let { profileUtil.fromMgdlToStringWithUnits(it) }
            val highText = summary.maxMgdl?.let { profileUtil.fromMgdlToStringWithUnits(it) }
            Text(
                if (lowText != null && highText != null) stringResource(UiStrings.ring_clock_hour_glucose, lowText, highText)
                else stringResource(UiStrings.ring_clock_hour_no_glucose),
                style = MaterialTheme.typography.bodyMedium
            )
            Text(stringResource(UiStrings.ring_clock_hour_insulin, summary.bolusU, summary.smbU), style = MaterialTheme.typography.bodyMedium)
            Text(stringResource(UiStrings.ring_clock_hour_carbs, summary.carbsG.roundToInt()), style = MaterialTheme.typography.bodyMedium)
        }
    }
}

/** Gaps longer than this are not joined by the glucose line (no sensor, a new sensor). */
private const val GAP_MINUTES = 15

private fun polar(c: Offset, r: Float, minuteOfDay: Double): Offset {
    val rad = RingClockLogic.angleDeg(minuteOfDay) * PI / 180.0
    return Offset(c.x + r * cos(rad).toFloat(), c.y + r * sin(rad).toFloat())
}
