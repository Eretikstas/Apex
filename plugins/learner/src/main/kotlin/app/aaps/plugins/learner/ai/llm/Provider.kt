package app.aaps.plugins.learner.ai.llm

/**
 * The four AI providers. In AIMI this enum sits inside `AiCoachingService`; here it has its own file so the meal photo
 * and the keys do not need the whole coach.
 */
enum class Provider { OPENAI, GEMINI, DEEPSEEK, CLAUDE }
