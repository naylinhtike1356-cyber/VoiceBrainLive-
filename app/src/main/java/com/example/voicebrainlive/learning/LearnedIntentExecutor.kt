package com.example.voicebrainlive.learning

import android.content.Context
import com.example.voicebrainlive.commands.PhoneCommandExecutor
import com.example.voicebrainlive.memory.SmartContinuationEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val MIN_VOICE_PHRASE_LEN = 4

/**
 * Runs safe commands immediately when learned patterns / behavior memory
 * are confident enough — without waiting for Gemini to interpret again.
 */
object LearnedIntentExecutor {

    data class FastPathResult(
        val resultMessage: String,
        val spokenHint: String,
        val commandType: String
    )

    suspend fun tryExecute(
        context: Context,
        userPhrase: String,
        executor: PhoneCommandExecutor
    ): FastPathResult? = withContext(Dispatchers.IO) {
        val phrase = userPhrase.trim()
        if (phrase.isBlank() || !IntentPatternLearner.enabled(context)) return@withContext null

        UserUtteranceContext.set(phrase)

        val analysis = SmartContinuationEngine.analyze(context, phrase)
        if (analysis == null || !analysis.shouldAutoExecute || analysis.source != SmartContinuationEngine.ContinuationSource.INTENT_PATTERN) {
            if (!PersonalClassifier.valid(phrase)) return@withContext null
            val prediction = PersonalClassifier.train(context)?.recognize(phrase) ?: return@withContext null
            if (!IntentPatternLearner.enabled(context)) return@withContext null
            if (prediction.exactOnly) {
                val hint = "“${prediction.title}” လို့ နားလည်ပါတယ်။ မလုပ်ရသေးပါ။ သင်ထားတဲ့ စကားအတိအကျ ပြန်သုံးပေးပါ။"
                return@withContext FastPathResult(hint, hint, prediction.tool)
            }
            val answer = executor.executeAsync(prediction.tool, null, prediction.mode)
            // Never teach the model from its own guesses.
            return@withContext FastPathResult(answer, answer, prediction.tool)
        }

        val target = analysis.suggestedTarget.takeIf { it.isNotBlank() }
        val mode = when (analysis.suggestedCommand) {
            "get_current_time", "get_time" -> "time"
            "get_current_date", "get_date" -> "date"
            else -> null
        }
        val result = executor.executeAsync(
            analysis.suggestedCommand,
            target,
            mode
        )

        IntentPatternLearner.observe(context, phrase, analysis.suggestedCommand, target, mode, result)
        FastPathResult(
            resultMessage = result,
            spokenHint = result,
            commandType = analysis.suggestedCommand
        )
    }

    /**
     * Voice-only fast path: run only when the user previously confirmed this exact phrase mapping,
     * so we avoid double-guessing ambiguous short utterances while Gemini is still listening.
     */
    suspend fun tryExecuteConfirmedVoice(
        context: Context,
        userPhrase: String,
        executor: PhoneCommandExecutor
    ): FastPathResult? = withContext(Dispatchers.IO) {
        val phrase = userPhrase.trim()
        if (phrase.length < MIN_VOICE_PHRASE_LEN) return@withContext null

        val learned = IntentPatternLearner.getIntentForPhrase(
            context,
            phrase,
            minConfidence = IntentPatternLearner.CONFIDENCE_AUTO_EXECUTE
        ) ?: return@withContext null
        if (!learned.confirmed) return@withContext null

        val analysis = SmartContinuationEngine.analyze(context, phrase) ?: return@withContext null
        if (!analysis.shouldAutoExecute) return@withContext null
        if (analysis.source != SmartContinuationEngine.ContinuationSource.INTENT_PATTERN) {
            return@withContext null
        }

        tryExecute(context, phrase, executor)
    }
}
