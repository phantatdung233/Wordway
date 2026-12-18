package com.wordway.shared.core.speech

import com.wordway.shared.core.packs.VERIFIED_ARCHIVE_MARKER_FILE
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Canonical cross-platform `manifest.json` contract for installed neural speech `ModelPack`
 * directories across KMP, Android (`LiteRT`), and iOS (`CoreML`) (ADR-0016).
 *
 * Strictly uses canonical `snake_case` JSON field names (`pack_id`, `runtime`, `model_files`,
 * `sample_rate_hz`, `buckets`, optional `tokens_file`, optional `entry_model`) and rejects
 * malformed, mismatched-extension, or path-traversal entries fail-closed.
 */
@Serializable
data class SpeechPackManifest(
    @SerialName("pack_id")
    val packId: String,
    @SerialName("runtime")
    val runtime: String = RUNTIME_LITERT,
    @SerialName("model_files")
    val modelFiles: List<String>,
    @SerialName("sample_rate_hz")
    val sampleRateHz: Int,
    @SerialName("buckets")
    val buckets: List<Int> = DEFAULT_BUCKETS,
    @SerialName("tokens_file")
    val tokensFile: String? = null,
    @SerialName("entry_model")
    val entryModel: String? = null,
) {
    /**
     * Ordered relative `.tflite` or `.mlmodelc` paths with [entryModel] first (when present)
     * followed by distinct [modelFiles] entries.
     */
    val orderedModelFiles: List<String>
        get() =
            buildList {
                entryModel?.let(::add)
                addAll(modelFiles)
            }.distinct()

    fun requiredModelExtension(): String? = requiredExtensionForRuntime(runtime)

    fun toJson(): String = encodeJson.encodeToString(serializer(), this)

    companion object {
        const val MANIFEST_FILE_NAME: String = "manifest.json"
        const val RUNTIME_LITERT: String = "litert"
        const val RUNTIME_COREML: String = "coreml"
        val SUPPORTED_RUNTIMES: Set<String> = setOf(RUNTIME_LITERT, RUNTIME_COREML)
        val DEFAULT_BUCKETS: List<Int> = listOf(32, 64, 96, 160)
        const val MIN_SAMPLE_RATE_HZ: Int = 8_000
        const val MAX_SAMPLE_RATE_HZ: Int = 48_000

        private val json =
            Json {
                ignoreUnknownKeys = true
            }

        private val encodeJson =
            Json {
                encodeDefaults = true
            }

        fun requiredExtensionForRuntime(runtime: String): String? =
            when (runtime.trim().lowercase()) {
                RUNTIME_LITERT -> ".tflite"
                RUNTIME_COREML -> ".mlmodelc"
                else -> null
            }

        fun parseJson(
            raw: String,
            expectedPackId: String? = null,
        ): SpeechPackManifest? {
            if (raw.isBlank()) return null
            val decoded =
                runCatching {
                    json.decodeFromString(serializer(), raw)
                }.getOrNull() ?: return null

            val normalizedPackId = decoded.packId.trim()
            if (normalizedPackId.isEmpty()) return null
            val normalizedExpected = expectedPackId?.trim()?.takeIf { it.isNotEmpty() }
            if (normalizedExpected != null && normalizedPackId != normalizedExpected) {
                return null
            }

            val normalizedRuntime = decoded.runtime.trim().lowercase()
            val requiredExt = requiredExtensionForRuntime(normalizedRuntime) ?: return null

            if (decoded.sampleRateHz !in MIN_SAMPLE_RATE_HZ..MAX_SAMPLE_RATE_HZ) {
                return null
            }

            val normalizedBuckets = decoded.buckets
            if (normalizedBuckets.isEmpty() || normalizedBuckets.any { it <= 0 }) {
                return null
            }
            for (idx in 1 until normalizedBuckets.size) {
                if (normalizedBuckets[idx] <= normalizedBuckets[idx - 1]) {
                    return null
                }
            }

            if (decoded.modelFiles.isEmpty()) return null
            val normalizedModelFiles = mutableListOf<String>()
            for (rawPath in decoded.modelFiles) {
                val safePath =
                    normalizeRelativePath(rawPath, requiredExtension = requiredExt) ?: return null
                normalizedModelFiles.add(safePath)
            }

            val normalizedEntryModel =
                if (decoded.entryModel != null) {
                    normalizeRelativePath(decoded.entryModel, requiredExtension = requiredExt)
                        ?: return null
                } else {
                    null
                }

            val normalizedTokensFile =
                if (decoded.tokensFile != null) {
                    normalizeRelativePath(decoded.tokensFile, requiredExtension = null) ?: return null
                } else {
                    null
                }

            return SpeechPackManifest(
                packId = normalizedPackId,
                runtime = normalizedRuntime,
                modelFiles = normalizedModelFiles.distinct(),
                sampleRateHz = decoded.sampleRateHz,
                buckets = normalizedBuckets,
                tokensFile = normalizedTokensFile,
                entryModel = normalizedEntryModel,
            )
        }

        fun normalizeRelativePath(
            rawPath: String,
            requiredExtension: String? = null,
        ): String? {
            val trimmed = rawPath.trim()
            if (trimmed.isEmpty()) return null
            if (trimmed.contains('\u0000') ||
                trimmed.startsWith("/") ||
                trimmed.startsWith("\\") ||
                trimmed.contains('\\')
            ) {
                return null
            }
            val withoutTrailingSlashes = trimmed.trimEnd('/')
            if (withoutTrailingSlashes.isEmpty()) return null

            val segments = withoutTrailingSlashes.split('/')
            for ((index, segment) in segments.withIndex()) {
                if (segment.isEmpty() || segment == "." || segment == "..") {
                    return null
                }
                if (index == 0 && segment.contains(':')) {
                    return null
                }
                if (segment == VERIFIED_ARCHIVE_MARKER_FILE) {
                    return null
                }
            }
            val normalized = segments.joinToString("/")
            if (requiredExtension != null && !normalized.lowercase().endsWith(requiredExtension)) {
                return null
            }
            return normalized
        }
    }
}
