package com.wordway.shared.core.speech

import com.wordway.shared.core.LanguageCode
import com.wordway.shared.core.packs.ModelPackCatalog
import com.wordway.shared.core.packs.ModelPackRole

data class ResolvedSpeechPack(
    val packId: String,
    val directoryPath: String,
)

/**
 * Shared neural TTS pack routing policy across Android (`LiteRT`) and iOS (`CoreML`) (ADR-0016):
 * - Honors an installed preferred pack that supports the requested language (ignoring removed or
 *   legacy persisted pack IDs cleanly); otherwise resolves `tts-supertonic3-multilang-v1` across
 *   its 5 supported languages (`vi, en, ja, ko, fr`), returning `null` for `zh` or uninstalled
 *   states so Chinese and fallback requests route cleanly to OS TTS.
 */
object SpeechPackRouter {
    private val SUPERTONIC3_LANGUAGES =
        setOf(
            LanguageCode.VI,
            LanguageCode.EN,
            LanguageCode.JA,
            LanguageCode.KO,
            LanguageCode.FR,
        )

    fun parseLanguageTag(languageTag: String): LanguageCode? {
        val primary =
            languageTag
                .trim()
                .lowercase()
                .substringBefore('-')
                .substringBefore('_')
        return when (primary) {
            "vi" -> LanguageCode.VI
            "en" -> LanguageCode.EN
            "ja" -> LanguageCode.JA
            "ko" -> LanguageCode.KO
            "zh" -> LanguageCode.ZH
            "fr" -> LanguageCode.FR
            else -> null
        }
    }

    fun supportsTtsLanguage(
        packId: String,
        language: LanguageCode,
    ): Boolean {
        val descriptor = ModelPackCatalog.descriptorFor(packId)
        if (descriptor != null) {
            return descriptor.packRole == ModelPackRole.SPEECH_TTS &&
                descriptor.isDirectoryPack &&
                language in descriptor.supportedLanguages
        }
        return when (packId) {
            ModelPackCatalog.SPEECH_TTS_SUPERTONIC3_PACK_ID -> language in SUPERTONIC3_LANGUAGES
            else -> false
        }
    }

    fun resolveTtsPack(
        language: LanguageCode,
        preferredPackId: String? = null,
        directoryLookup: (String) -> String?,
    ): ResolvedSpeechPack? {
        fun tryPack(packId: String): ResolvedSpeechPack? {
            if (!supportsTtsLanguage(packId, language)) return null
            val path = directoryLookup(packId)?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            return ResolvedSpeechPack(packId = packId, directoryPath = path)
        }

        val normalizedPreferred = preferredPackId?.trim()?.takeIf { it.isNotEmpty() }
        if (normalizedPreferred != null) {
            tryPack(normalizedPreferred)?.let { return it }
        }

        return tryPack(ModelPackCatalog.SPEECH_TTS_SUPERTONIC3_PACK_ID)
    }
}
