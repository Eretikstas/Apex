package app.aaps.plugins.learner.ai.advisor.meal

import app.aaps.core.interfaces.concurrent.aapsIoDispatcher
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.plugins.learner.ai.llm.Provider
import app.aaps.plugins.learner.ai.llm.AimiLlmSettings
import app.aaps.plugins.learner.ai.llm.gemini.GeminiModelResolver
import app.aaps.plugins.learner.ai.utils.AimiHttp
import kotlinx.coroutines.withContext

/**
 * Food Recognition Service - Multi-Model Support
 * Supports OpenAI, Gemini, DeepSeek, and Claude vision APIs
 * Uses Factory pattern to select provider based on preferences
 */
class FoodRecognitionService(
    private val geminiModelResolver: GeminiModelResolver,
    private val preferences: Preferences,
    private val aapsLogger: AAPSLogger,
    private val aimiHttp: AimiHttp
) {

    /**
     * Factory: the vision provider for the provider picked in preferences, and its API key.
     * The stored id is compared without case; an unknown id falls back to OpenAI.
     */
    private fun getProvider(): Pair<AIVisionProvider, String> {
        val selection = AimiLlmSettings.resolve(preferences)
        val vision = when (selection.provider) {
            Provider.OPENAI   -> OpenAIVisionProvider(aimiHttp)
            Provider.GEMINI   -> GeminiVisionProvider(geminiModelResolver, aapsLogger, aimiHttp)
            Provider.DEEPSEEK -> DeepSeekVisionProvider(aimiHttp)
            Provider.CLAUDE   -> ClaudeVisionProvider(aimiHttp)
        }
        return vision to selection.apiKey
    }

    /**
     * Estimate carbs and macros from food image
     * Uses currently selected provider from preferences
     */
    suspend fun estimateCarbsFromImage(image: AimiImage, userDescription: String = ""): EstimationResult =
        withContext(aapsIoDispatcher) {
            val (provider, apiKey) = getProvider()

            if (apiKey.isBlank()) {
                return@withContext FoodAnalysisPrompt.emptyErrorResult(
                    "API Key Missing",
                    "Please configure ${provider.displayName} API key in the learner: Our settings → AI."
                )
            }

            try {
                // AIMI added its Harmonia patient state here. AutoISF has none, so the user text goes as it is.
                provider.estimateFromImage(image, userDescription, apiKey)
            } catch (e: Exception) {
                FoodAnalysisPrompt.emptyErrorResult(
                    "Error",
                    "${provider.displayName} Error: ${e.message}"
                )
            }
        }
}
