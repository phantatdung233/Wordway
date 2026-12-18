package com.wordway.shared.core.speech

import com.wordway.shared.core.LanguageCode
import kotlinx.coroutines.flow.StateFlow

/**
 * Outcome of a single speech recognition capture turn (ADR-0010, ADR-0016).
 */
sealed interface SpeechRecognitionResult {
    data class Transcript(
        val text: String,
    ) : SpeechRecognitionResult

    data object Cancelled : SpeechRecognitionResult

    data class Unavailable(
        val reason: String,
    ) : SpeechRecognitionResult

    data class Failed(
        val reason: String,
        val shouldFallbackToAudio: Boolean = true,
    ) : SpeechRecognitionResult
}

/**
 * Narrow OS / ML Kit ASR port satisfied by Google ML Kit GenAI Speech Recognition + Android
 * `SpeechRecognizer`, iOS `SFSpeechRecognizer`, and ADR-0007 Gemma 4 multimodal audio fallback.
 */
interface SpeechRecognizerPort {
    fun isAvailable(language: LanguageCode): Boolean

    suspend fun listenOnce(
        languageTag: String,
        onPartial: (String) -> Unit = {},
        onRmsChanged: (Float) -> Unit = {},
    ): SpeechRecognitionResult

    fun stopListening()

    fun cancel()
}

/**
 * Optional diagnostic surface for ASR adapters that track active backend engine selection
 * (`mlkit-genai`, `system`, `gemma-audio`) and structured fallback reasons (ADR-0016).
 */
interface DiagnosticSpeechRecognizerPort : SpeechRecognizerPort {
    val lastEngineUsed: StateFlow<String?>
    val lastFallbackReason: StateFlow<String?>
}

object SpeechEngineIds {
    const val ENGINE_SYSTEM_TTS = "system"
    const val ENGINE_MLKIT_GENAI_ASR = "mlkit-genai"
    const val ENGINE_SYSTEM_ASR = "system"
    const val ENGINE_GEMMA_AUDIO_FALLBACK = "gemma-audio"
}

object NoOpSpeechRecognizerPort : SpeechRecognizerPort {
    override fun isAvailable(language: LanguageCode): Boolean = false

    override suspend fun listenOnce(
        languageTag: String,
        onPartial: (String) -> Unit,
        onRmsChanged: (Float) -> Unit,
    ): SpeechRecognitionResult = SpeechRecognitionResult.Unavailable("Trình nhận dạng giọng nói chưa được cấu hình.")

    override fun stopListening() = Unit

    override fun cancel() = Unit
}
