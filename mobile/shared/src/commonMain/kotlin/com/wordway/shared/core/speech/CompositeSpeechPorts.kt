package com.wordway.shared.core.speech

import com.wordway.shared.core.LanguageCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Platform-specific neural TTS runner backed by LiteRT (Android) or CoreML (iOS) (ADR-0016).
 */
interface NeuralTtsRunner {
    suspend fun speak(
        pack: ResolvedSpeechPack,
        text: String,
        language: LanguageCode,
        speechRate: Float,
        voiceId: String?,
    )

    suspend fun prefetch(
        pack: ResolvedSpeechPack,
        text: String,
        language: LanguageCode,
        speechRate: Float,
        voiceId: String?,
    ) {}

    fun stop()

    fun evictSessions()
}

/**
 * Shared KMP composite TTS adapter (ADR-0010, ADR-0016) combining:
 * 1. Installed neural TTS pack routing via [SpeechPackRouter.resolveTtsPack].
 * 2. RAM-safe eviction & low-RAM mid-inference gating via [SpeechMemoryGate].
 * 3. Instant fallback to OS [fallbackPort] with explicit diagnostic telemetry (never silent swallow).
 */
class CompositeNeuralTextToSpeechPort(
    private val neuralRunner: NeuralTtsRunner,
    private val fallbackPort: TextToSpeechPort? = null,
    private val directoryLookup: (packId: String) -> String?,
    private val speechMemoryGate: SpeechMemoryGate,
    private val preferredPackIdProvider: () -> String? = { null },
    private val onFallbackDiagnostic: ((String) -> Unit)? = null,
) : TextToSpeechPort {
    private val _lastNeuralTtsFallbackReason = MutableStateFlow<String?>(null)
    val lastNeuralTtsFallbackReason: StateFlow<String?> = _lastNeuralTtsFallbackReason.asStateFlow()

    private val _lastTtsEngineUsed = MutableStateFlow<String?>(null)
    val lastTtsEngineUsed: StateFlow<String?> = _lastTtsEngineUsed.asStateFlow()

    init {
        speechMemoryGate.registerEvictionListener {
            neuralRunner.evictSessions()
        }
    }

    override fun hasVoiceFor(language: LanguageCode): Boolean {
        val resolved = resolveIfAllowed(language)
        return resolved != null || (fallbackPort?.hasVoiceFor(language) == true)
    }

    override suspend fun speak(
        text: String,
        language: LanguageCode,
        speechRate: Float,
        voiceId: String?,
    ) {
        var failureDiagnostic: String? = null
        if (speechMemoryGate.tryAcquireSpeechExecution()) {
            var spokenByNeural = false
            try {
                val resolved =
                    SpeechPackRouter.resolveTtsPack(
                        language = language,
                        preferredPackId = preferredPackIdProvider(),
                        directoryLookup = directoryLookup,
                    )
                if (resolved != null) {
                    try {
                        neuralRunner.speak(
                            pack = resolved,
                            text = text,
                            language = language,
                            speechRate = speechRate,
                            voiceId = voiceId,
                        )
                        _lastNeuralTtsFallbackReason.value = null
                        _lastTtsEngineUsed.value = resolved.packId
                        spokenByNeural = true
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Throwable) {
                        failureDiagnostic = formatThrowableDiagnostic(resolved.packId, error)
                        runCatching { neuralRunner.evictSessions() }
                    }
                }
            } finally {
                speechMemoryGate.releaseSpeechExecution()
            }
            if (spokenByNeural) return
        } else {
            failureDiagnostic =
                if (fallbackPort != null) {
                    LOW_RAM_TTS_FALLBACK_REASON_VI
                } else {
                    LOW_RAM_TTS_BLOCKED_REASON_VI
                }
        }
        val fallback = fallbackPort
        if (fallback == null) {
            recordFallback(failureDiagnostic)
            return
        }
        recordFallback(failureDiagnostic)
        _lastTtsEngineUsed.value = ENGINE_SYSTEM_TTS
        try {
            fallback.speak(
                text = text,
                language = language,
                speechRate = speechRate,
                voiceId = voiceId,
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (fallbackError: Throwable) {
            val combinedDiagnostic =
                listOfNotNull(
                    failureDiagnostic?.trim()?.takeIf { it.isNotEmpty() },
                    fallbackError.message?.trim()?.takeIf { it.isNotEmpty() },
                ).joinToString(" | ")
            recordFallback(combinedDiagnostic.ifEmpty { null })
        }
    }

    override suspend fun prefetch(
        text: String,
        language: LanguageCode,
        speechRate: Float,
        voiceId: String?,
    ) {
        if (text.isBlank()) return
        if (speechMemoryGate.tryAcquireSpeechExecution()) {
            var handled = false
            try {
                val resolved =
                    SpeechPackRouter.resolveTtsPack(
                        language = language,
                        preferredPackId = preferredPackIdProvider(),
                        directoryLookup = directoryLookup,
                    )
                if (resolved != null) {
                    handled = true
                    try {
                        neuralRunner.prefetch(
                            pack = resolved,
                            text = text,
                            language = language,
                            speechRate = speechRate,
                            voiceId = voiceId,
                        )
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Throwable) {
                        // Best-effort neural prefetch; actual speak() records diagnostics or falls back.
                    }
                }
            } finally {
                speechMemoryGate.releaseSpeechExecution()
            }
            if (handled) return
        }
        fallbackPort?.prefetch(
            text = text,
            language = language,
            speechRate = speechRate,
            voiceId = voiceId,
        )
    }

    override fun stop() {
        runCatching { neuralRunner.stop() }
        fallbackPort?.let { port -> runCatching { port.stop() } }
    }

    private fun recordFallback(reason: String?) {
        _lastNeuralTtsFallbackReason.value = reason
        if (reason != null) {
            runCatching { onFallbackDiagnostic?.invoke(reason) }
        }
    }

    private fun resolveIfAllowed(language: LanguageCode): ResolvedSpeechPack? {
        if (!speechMemoryGate.canLoadNeuralSpeech()) return null
        return SpeechPackRouter.resolveTtsPack(
            language = language,
            preferredPackId = preferredPackIdProvider(),
            directoryLookup = directoryLookup,
        )
    }

    companion object {
        const val ENGINE_SYSTEM_TTS = SpeechEngineIds.ENGINE_SYSTEM_TTS
        const val LOW_RAM_TTS_FALLBACK_REASON_VI =
            "RAM đang ưu tiên AI trên máy — tạm dùng giọng hệ thống."
        const val LOW_RAM_TTS_BLOCKED_REASON_VI =
            "RAM đang ưu tiên AI trên máy — tạm dừng giọng đọc."
    }
}

private fun formatThrowableDiagnostic(
    packId: String,
    error: Throwable,
): String =
    buildString {
        append(packId)
        append(": ")
        append(error::class.simpleName ?: "Error")
        error.message?.trim()?.takeIf { it.isNotEmpty() }?.let { msg ->
            append(" — ")
            append(msg)
        }
    }
