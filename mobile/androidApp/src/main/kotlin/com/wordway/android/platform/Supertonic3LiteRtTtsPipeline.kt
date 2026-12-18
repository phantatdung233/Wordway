package com.wordway.android.platform

import com.google.ai.edge.litert.Accelerator
import com.google.ai.edge.litert.CompiledModel
import com.google.ai.edge.litert.TensorBuffer
import com.wordway.shared.core.LanguageCode
import com.wordway.shared.core.speech.SpeechPackManifest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.float
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.text.Normalizer
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

class LiteRtSpeechFallbackException(
    message: String,
    cause: Throwable? = null,
) : RuntimeException(message, cause)

interface LiteRtModelSession : AutoCloseable {
    val modelPath: String

    fun run(
        signature: String,
        floatInputs: Map<String, FloatArray> = emptyMap(),
        intInputs: Map<String, IntArray> = emptyMap(),
        outputName: String = DEFAULT_OUTPUT_NAME,
    ): FloatArray

    companion object {
        const val DEFAULT_OUTPUT_NAME = "output_0"
    }
}

interface LiteRtModelLoader : AutoCloseable {
    fun loadModel(modelFile: File): LiteRtModelSession
}

/**
 * Loads LiteRT 2.4.1 [CompiledModel] sessions strictly on `Accelerator.CPU` with 4 XNNPack threads
 * (ADR-0016: Mali-G57 OpenCL fails on ConvNeXt/GATHER_ND and slows CPU-bound TTS synthesis).
 */
class AndroidLiteRtModelLoader(
    private val numThreads: Int = DEFAULT_NUM_THREADS,
) : LiteRtModelLoader {
    override fun loadModel(modelFile: File): LiteRtModelSession {
        val options =
            CompiledModel.Options(Accelerator.CPU).apply {
                cpuOptions = CompiledModel.CpuOptions(numThreads = numThreads)
            }
        val compiledModel = CompiledModel.create(modelFile.absolutePath, options)
        return AndroidLiteRtModelSession(
            compiledModel = compiledModel,
            modelPath = modelFile.absolutePath,
        )
    }

    override fun close() = Unit

    private class AndroidLiteRtModelSession(
        private val compiledModel: CompiledModel,
        override val modelPath: String,
    ) : LiteRtModelSession {
        private val sessionLock = Any()
        private var closed = false

        override fun run(
            signature: String,
            floatInputs: Map<String, FloatArray>,
            intInputs: Map<String, IntArray>,
            outputName: String,
        ): FloatArray =
            synchronized(sessionLock) {
                check(!closed) { "LiteRT session already closed: $modelPath" }
                val inputBuffers = linkedMapOf<String, TensorBuffer>()
                var outputBuffer: TensorBuffer? = null
                try {
                    for ((name, data) in floatInputs) {
                        val buffer = compiledModel.createInputBuffer(inputName = name, signature = signature)
                        inputBuffers[name] = buffer
                        buffer.writeFloat(data)
                    }
                    for ((name, data) in intInputs) {
                        val buffer = compiledModel.createInputBuffer(inputName = name, signature = signature)
                        inputBuffers[name] = buffer
                        buffer.writeInt(data)
                    }
                    val outBuf = compiledModel.createOutputBuffer(outputName = outputName, signature = signature)
                    outputBuffer = outBuf
                    compiledModel.run(inputBuffers, mapOf(outputName to outBuf), signature = signature)
                    return outBuf.readFloat()
                } finally {
                    outputBuffer?.let { buffer -> runCatching { buffer.close() } }
                    inputBuffers.values.forEach { buffer -> runCatching { buffer.close() } }
                }
            }

        override fun close() {
            synchronized(sessionLock) {
                if (!closed) {
                    closed = true
                    runCatching { compiledModel.close() }
                }
            }
        }
    }

    companion object {
        const val DEFAULT_NUM_THREADS = 4
    }
}

private class SynchronizedLiteRtModelSession(
    private val delegate: LiteRtModelSession,
) : LiteRtModelSession {
    private val handleLock = Any()
    private var closed = false

    override val modelPath: String
        get() = delegate.modelPath

    override fun run(
        signature: String,
        floatInputs: Map<String, FloatArray>,
        intInputs: Map<String, IntArray>,
        outputName: String,
    ): FloatArray =
        synchronized(handleLock) {
            check(!closed) { "LiteRT session already closed: $modelPath" }
            delegate.run(
                signature = signature,
                floatInputs = floatInputs,
                intInputs = intInputs,
                outputName = outputName,
            )
        }

    override fun close() {
        synchronized(handleLock) {
            if (!closed) {
                closed = true
                runCatching { delegate.close() }
            }
        }
    }
}

internal class LiteRtModelCache(
    private val loader: LiteRtModelLoader,
) {
    private val lock = Any()
    private val sessionsByPath = mutableMapOf<String, LiteRtModelSession>()

    fun getOrLoad(modelFile: File): LiteRtModelSession {
        val key = modelFile.absolutePath
        synchronized(lock) {
            sessionsByPath[key]?.let { return it }
            val created = SynchronizedLiteRtModelSession(loader.loadModel(modelFile))
            sessionsByPath[key] = created
            return created
        }
    }

    fun evictAll() {
        val handles =
            synchronized(lock) {
                val snapshot = sessionsByPath.values.toList()
                sessionsByPath.clear()
                snapshot
            }
        handles.forEach { handle ->
            runCatching { handle.close() }
        }
    }
}

data class Supertonic3Config(
    val sampleRate: Int = DEFAULT_SAMPLE_RATE,
    val baseChunkSize: Int = DEFAULT_BASE_CHUNK_SIZE,
    val chunkCompressFactor: Int = DEFAULT_CHUNK_COMPRESS_FACTOR,
    val latentDim: Int = DEFAULT_LATENT_DIM,
) {
    val chunkSize: Int
        get() = baseChunkSize * chunkCompressFactor

    val effectiveLatentDim: Int
        get() = latentDim * chunkCompressFactor

    companion object {
        const val DEFAULT_SAMPLE_RATE = 44_100
        const val DEFAULT_BASE_CHUNK_SIZE = 512
        const val DEFAULT_CHUNK_COMPRESS_FACTOR = 6
        const val DEFAULT_LATENT_DIM = 24

        fun parseJson(raw: String): Supertonic3Config {
            val root = Json.parseToJsonElement(raw).jsonObject
            val ae = root["ae"]?.jsonObject
            val ttl = root["ttl"]?.jsonObject
            return Supertonic3Config(
                sampleRate = ae?.get("sample_rate")?.jsonPrimitive?.int ?: DEFAULT_SAMPLE_RATE,
                baseChunkSize = ae?.get("base_chunk_size")?.jsonPrimitive?.int ?: DEFAULT_BASE_CHUNK_SIZE,
                chunkCompressFactor =
                    ttl?.get("chunk_compress_factor")?.jsonPrimitive?.int
                        ?: DEFAULT_CHUNK_COMPRESS_FACTOR,
                latentDim = ttl?.get("latent_dim")?.jsonPrimitive?.int ?: DEFAULT_LATENT_DIM,
            )
        }
    }
}

data class Supertonic3VoiceStyle(
    val ttlData: FloatArray,
    val ttlShape: IntArray,
    val dpData: FloatArray,
    val dpShape: IntArray,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is Supertonic3VoiceStyle) return false
        return ttlData.contentEquals(other.ttlData) &&
            ttlShape.contentEquals(other.ttlShape) &&
            dpData.contentEquals(other.dpData) &&
            dpShape.contentEquals(other.dpShape)
    }

    override fun hashCode(): Int {
        var result = ttlData.contentHashCode()
        result = 31 * result + ttlShape.contentHashCode()
        result = 31 * result + dpData.contentHashCode()
        result = 31 * result + dpShape.contentHashCode()
        return result
    }

    companion object {
        fun parseJson(raw: String): Supertonic3VoiceStyle {
            val root = Json.parseToJsonElement(raw).jsonObject
            val ttlObj =
                root["style_ttl"]?.jsonObject
                    ?: throw LiteRtSpeechFallbackException("Supertonic 3 voice style thiếu style_ttl")
            val dpObj =
                root["style_dp"]?.jsonObject
                    ?: throw LiteRtSpeechFallbackException("Supertonic 3 voice style thiếu style_dp")
            val (ttlData, ttlShape) = parseStyleComponent(ttlObj, "style_ttl")
            val (dpData, dpShape) = parseStyleComponent(dpObj, "style_dp")
            return Supertonic3VoiceStyle(
                ttlData = ttlData,
                ttlShape = ttlShape,
                dpData = dpData,
                dpShape = dpShape,
            )
        }

        private fun parseStyleComponent(
            component: JsonObject,
            fieldName: String,
        ): Pair<FloatArray, IntArray> {
            val dimsElement =
                component["dims"]?.jsonArray
                    ?: throw LiteRtSpeechFallbackException("Supertonic 3 $fieldName thiếu dims")
            val shape = IntArray(dimsElement.size) { idx -> dimsElement[idx].jsonPrimitive.int }
            var expectedCount = 1L
            for (d in shape) {
                if (d <= 0) {
                    throw LiteRtSpeechFallbackException("Supertonic 3 $fieldName có kích thước không hợp lệ $d")
                }
                expectedCount *= d.toLong()
            }
            val dataElement =
                component["data"]
                    ?: throw LiteRtSpeechFallbackException("Supertonic 3 $fieldName thiếu data")
            val flat = ArrayList<Float>(expectedCount.toInt())
            flattenFloatJson(dataElement, flat)
            if (flat.size.toLong() != expectedCount) {
                throw LiteRtSpeechFallbackException(
                    "Supertonic 3 $fieldName số phần tử ${flat.size} != kỳ vọng $expectedCount",
                )
            }
            val data = FloatArray(flat.size) { idx -> flat[idx] }
            return data to shape
        }

        private fun flattenFloatJson(
            element: JsonElement,
            out: MutableList<Float>,
        ) {
            when (element) {
                is JsonPrimitive -> out.add(element.float)
                is JsonArray -> element.forEach { child -> flattenFloatJson(child, out) }
                else ->
                    throw LiteRtSpeechFallbackException("Định dạng dữ liệu style JSON Supertonic 3 không hợp lệ")
            }
        }
    }
}

data class Supertonic3EncodedText(
    val textIds: IntArray,
    val mappedContentTokens: Int,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is Supertonic3EncodedText) return false
        return textIds.contentEquals(other.textIds) && mappedContentTokens == other.mappedContentTokens
    }

    override fun hashCode(): Int {
        var result = textIds.contentHashCode()
        result = 31 * result + mappedContentTokens
        return result
    }
}

/**
 * Pure Kotlin Unicode NFKD + chunking + token-budget text frontend for `Supertone/supertonic-3`
 * matching LiteRT fixed-bucket tensor limits (`b32, b64, b96, b160`).
 */
object Supertonic3TextProcessor {
    const val DEFAULT_MAX_BUCKET_TOKENS = 160
    const val SAFE_LATIN_CHUNK_CHARS = 140
    const val SAFE_CJK_CHUNK_CHARS = 80

    val AVAILABLE_LANGS: Set<String> =
        setOf(
            "en",
            "ko",
            "ja",
            "ar",
            "bg",
            "cs",
            "da",
            "de",
            "el",
            "es",
            "et",
            "fi",
            "fr",
            "hi",
            "hr",
            "hu",
            "id",
            "it",
            "lt",
            "lv",
            "nl",
            "pl",
            "pt",
            "ro",
            "ru",
            "sk",
            "sl",
            "sv",
            "tr",
            "uk",
            "vi",
        )

    private val SYMBOL_REPLACEMENTS: List<Pair<String, String>> =
        listOf(
            "\u2013" to "-",
            "\u2011" to "-",
            "\u2014" to "-",
            "_" to " ",
            "\u201c" to "\"",
            "\u201d" to "\"",
            "\u2018" to "'",
            "\u2019" to "'",
            "\u00b4" to "'",
            "`" to "'",
            "[" to " ",
            "]" to " ",
            "|" to " ",
            "/" to " ",
            "#" to " ",
            "\u2192" to " ",
            "\u2190" to " ",
        )

    private val SPECIAL_SYMBOLS_REGEX = Regex("[♥☆♡©\\\\]")

    private val EXPR_REPLACEMENTS: List<Pair<String, String>> =
        listOf(
            "@" to " at ",
            "e.g.," to "for example, ",
            "i.e.," to "that is, ",
        )

    private val PUNCT_SPACING_REPLACEMENTS: List<Pair<String, String>> =
        listOf(
            " ," to ",",
            " ." to ".",
            " !" to "!",
            " ?" to "?",
            " ;" to ";",
            " :" to ":",
            " '" to "'",
        )

    private val TERMINAL_PUNCT_REGEX =
        Regex("[.!?;:,'\"\u201C\u201D\u2018\u2019)\\]}…。」』】〉》›»]$")

    private val PARAGRAPH_SPLIT_REGEX = Regex("\\n\\s*\\n+")

    private val SENTENCE_SPLIT_REGEX =
        Regex(
            "(?<!Mr\\.)(?<!Mrs\\.)(?<!Ms\\.)(?<!Dr\\.)(?<!Prof\\.)(?<!Sr\\.)(?<!Jr\\.)" +
                "(?<!Ph\\.D\\.)(?<!etc\\.)(?<!e\\.g\\.)(?<!i\\.e\\.)(?<!vs\\.)(?<!Inc\\.)" +
                "(?<!Ltd\\.)(?<!Co\\.)(?<!Corp\\.)(?<!St\\.)(?<!Ave\\.)(?<!Blvd\\.)" +
                "(?<!\\b[A-Z]\\.)(?:(?<=[.!?])\\s+|(?<=[。！？])\\s*)",
        )

    private val CLAUSE_SPLIT_REGEX = Regex("(?<=[,、，])\\s*")

    private val MULTI_WHITESPACE_REGEX = Regex("\\s+")

    private val CJK_JOIN_NO_SPACE_CHARS = setOf('。', '！', '？', '、', '，')

    private val SPLIT_PUNCT_CHARS = setOf(',', ';', ':', '.', '!', '?', '、', '，', '。')

    fun mapLanguageTag(language: LanguageCode): String =
        when (language) {
            LanguageCode.VI -> "vi"
            LanguageCode.EN -> "en"
            LanguageCode.JA -> "ja"
            LanguageCode.KO -> "ko"
            LanguageCode.FR -> "fr"
            LanguageCode.ZH ->
                throw LiteRtSpeechFallbackException(
                    "Supertonic 3 chưa hỗ trợ tiếng Trung (zh) — chuyển sang giọng hệ thống.",
                )
        }

    fun parseUnicodeIndexer(rawJson: String): IntArray {
        val arr = Json.parseToJsonElement(rawJson).jsonArray
        return IntArray(arr.size) { idx -> arr[idx].jsonPrimitive.int }
    }

    fun normalizeChunkForStepBudget(rawChunk: String): String {
        var text = Normalizer.normalize(rawChunk, Normalizer.Form.NFC)
        text = stripEmojis(text)
        for ((old, replacement) in SYMBOL_REPLACEMENTS) {
            text = text.replace(old, replacement)
        }
        text = SPECIAL_SYMBOLS_REGEX.replace(text, "")
        text = MULTI_WHITESPACE_REGEX.replace(text, " ").trim()
        return text
    }

    fun preprocessText(
        rawText: String,
        langTag: String,
    ): String {
        if (langTag !in AVAILABLE_LANGS) {
            throw LiteRtSpeechFallbackException(
                "Supertonic 3 không hỗ trợ mã ngôn ngữ '$langTag' — chuyển sang giọng hệ thống.",
            )
        }
        val normalizedLang = langTag
        var text = Normalizer.normalize(rawText, Normalizer.Form.NFKD)

        text = stripEmojis(text)

        for ((old, replacement) in SYMBOL_REPLACEMENTS) {
            text = text.replace(old, replacement)
        }
        text = SPECIAL_SYMBOLS_REGEX.replace(text, "")
        for ((old, replacement) in EXPR_REPLACEMENTS) {
            text = text.replace(old, replacement)
        }
        for ((old, replacement) in PUNCT_SPACING_REPLACEMENTS) {
            text = text.replace(old, replacement)
        }
        while (text.contains("\"\"")) {
            text = text.replace("\"\"", "\"")
        }
        while (text.contains("''")) {
            text = text.replace("''", "'")
        }
        while (text.contains("``")) {
            text = text.replace("``", "`")
        }
        text = MULTI_WHITESPACE_REGEX.replace(text, " ").trim()

        if (text.isNotEmpty() && !TERMINAL_PUNCT_REGEX.containsMatchIn(text)) {
            text += "."
        }
        return "<$normalizedLang>$text</$normalizedLang>"
    }

    fun chunkText(
        rawText: String,
        langTag: String,
        indexer: IntArray? = null,
        maxBucketTokens: Int = DEFAULT_MAX_BUCKET_TOKENS,
    ): List<String> {
        val maxLen = if (langTag == "ko" || langTag == "ja") SAFE_CJK_CHUNK_CHARS else SAFE_LATIN_CHUNK_CHARS
        val trimmed = rawText.trim()
        if (trimmed.isEmpty()) return emptyList()

        val paragraphs = PARAGRAPH_SPLIT_REGEX.split(trimmed).map { it.trim() }.filter { it.isNotEmpty() }
        val initialChunks = mutableListOf<String>()

        for (paragraph in paragraphs) {
            if (paragraph.length <= maxLen) {
                initialChunks.add(paragraph)
                continue
            }
            val sentences = SENTENCE_SPLIT_REGEX.split(paragraph).map { it.trim() }.filter { it.isNotEmpty() }
            var current = ""
            for (sentence in sentences) {
                val sep =
                    if (langTag == "ja" && current.lastOrNull() in CJK_JOIN_NO_SPACE_CHARS) {
                        ""
                    } else {
                        " "
                    }
                if (sentence.length > maxLen) {
                    if (current.isNotEmpty()) {
                        initialChunks.add(current.trim())
                        current = ""
                    }
                    splitOversizedSentence(sentence, maxLen, langTag, initialChunks)
                } else if (current.isEmpty()) {
                    current = sentence
                } else if (current.length + sep.length + sentence.length <= maxLen) {
                    current = "$current$sep$sentence"
                } else {
                    initialChunks.add(current.trim())
                    current = sentence
                }
            }
            if (current.isNotEmpty()) {
                initialChunks.add(current.trim())
            }
        }

        val bounded = mutableListOf<String>()
        for (chunk in initialChunks) {
            enforceTokenBudget(
                chunk = chunk,
                langTag = langTag,
                indexer = indexer,
                maxBucketTokens = maxBucketTokens,
                out = bounded,
            )
        }
        return bounded
    }

    fun encodeText(
        rawChunk: String,
        language: LanguageCode,
        indexer: IntArray,
    ): Supertonic3EncodedText {
        val langTag = mapLanguageTag(language)
        return encodeWithTag(rawChunk = rawChunk, langTag = langTag, indexer = indexer)
    }

    internal fun encodeWithTag(
        rawChunk: String,
        langTag: String,
        indexer: IntArray,
    ): Supertonic3EncodedText {
        val wrapped = preprocessText(rawChunk, langTag)
        val openTag = "<$langTag>"
        val closeTag = "</$langTag>"
        val innerStart = openTag.length
        val innerEnd = (wrapped.length - closeTag.length).coerceAtLeast(innerStart)

        val tokenIds = ArrayList<Int>(wrapped.length)
        var mappedContentTokens = 0
        var idx = 0
        while (idx < wrapped.length) {
            val codePoint = wrapped.codePointAt(idx)
            val charCount = Character.charCount(codePoint)
            val mapped = if (codePoint in indexer.indices) indexer[codePoint] else -1
            if (mapped >= 0) {
                tokenIds.add(mapped)
                if (idx in innerStart until innerEnd && !Character.isWhitespace(codePoint) && codePoint != '.'.code) {
                    mappedContentTokens += 1
                }
            }
            idx += charCount
        }

        return Supertonic3EncodedText(
            textIds = IntArray(tokenIds.size) { tokenIds[it] },
            mappedContentTokens = mappedContentTokens,
        )
    }

    private fun estimateWrappedCodePoints(
        rawChunk: String,
        langTag: String,
    ): Int = preprocessText(rawChunk, langTag).codePointCount(0, preprocessText(rawChunk, langTag).length)

    private fun tokenCountForChunk(
        chunk: String,
        langTag: String,
        indexer: IntArray?,
    ): Int =
        if (indexer != null) {
            encodeWithTag(rawChunk = chunk, langTag = langTag, indexer = indexer).textIds.size
        } else {
            estimateWrappedCodePoints(rawChunk = chunk, langTag = langTag)
        }

    private fun enforceTokenBudget(
        chunk: String,
        langTag: String,
        indexer: IntArray?,
        maxBucketTokens: Int,
        out: MutableList<String>,
    ) {
        val trimmed = chunk.trim()
        if (trimmed.isEmpty()) return
        val count = tokenCountForChunk(trimmed, langTag, indexer)
        if (count <= maxBucketTokens || trimmed.length <= 1) {
            out.add(trimmed)
            return
        }
        val (left, right) = splitChunkNearMidpoint(trimmed)
        if (left.isEmpty() || right.isEmpty()) {
            out.add(trimmed)
            return
        }
        enforceTokenBudget(left, langTag, indexer, maxBucketTokens, out)
        enforceTokenBudget(right, langTag, indexer, maxBucketTokens, out)
    }

    internal fun splitChunkNearMidpoint(text: String): Pair<String, String> {
        val mid = text.length / 2
        val punctIndices =
            text.indices.filter { idx ->
                text[idx] in SPLIT_PUNCT_CHARS
            }
        val splitAfterPunct = punctIndices.minByOrNull { kotlin.math.abs(it - mid) }
        if (splitAfterPunct != null && splitAfterPunct in 2 until (text.length - 2)) {
            val left = text.substring(0, splitAfterPunct + 1).trim()
            val right = text.substring(splitAfterPunct + 1).trim()
            if (left.isNotEmpty() && right.isNotEmpty()) {
                return left to right
            }
        }
        val spaceIndices = text.indices.filter { idx -> text[idx].isWhitespace() }
        val splitAtSpace = spaceIndices.minByOrNull { kotlin.math.abs(it - mid) }
        if (splitAtSpace != null && splitAtSpace in 1 until (text.length - 1)) {
            val left = text.substring(0, splitAtSpace).trim()
            val right = text.substring(splitAtSpace + 1).trim()
            if (left.isNotEmpty() && right.isNotEmpty()) {
                return left to right
            }
        }
        val safeMid =
            if (mid in 1 until text.length && Character.isLowSurrogate(text[mid])) {
                (mid - 1).coerceAtLeast(1)
            } else {
                mid.coerceIn(1, text.length - 1)
            }
        return text.substring(0, safeMid).trim() to text.substring(safeMid).trim()
    }

    private fun splitOversizedSentence(
        sentence: String,
        maxLen: Int,
        langTag: String,
        out: MutableList<String>,
    ) {
        val clauseParts = CLAUSE_SPLIT_REGEX.split(sentence).map { it.trim() }.filter { it.isNotEmpty() }
        var current = ""
        for (part in clauseParts) {
            val sep =
                if (langTag == "ja" && current.lastOrNull() in CJK_JOIN_NO_SPACE_CHARS) {
                    ""
                } else {
                    " "
                }
            if (part.length > maxLen) {
                if (current.isNotEmpty()) {
                    out.add(current.trim())
                    current = ""
                }
                val words = MULTI_WHITESPACE_REGEX.split(part).filter { it.isNotEmpty() }
                var wordChunk = ""
                for (word in words) {
                    if (word.length > maxLen) {
                        if (wordChunk.isNotEmpty()) {
                            out.add(wordChunk.trim())
                            wordChunk = ""
                        }
                        var cursor = 0
                        while (cursor < word.length) {
                            var end = (cursor + maxLen).coerceAtMost(word.length)
                            if (end < word.length && Character.isLowSurrogate(word[end])) {
                                end = (end - 1).coerceAtLeast(cursor + 1)
                            }
                            out.add(word.substring(cursor, end))
                            cursor = end
                        }
                    } else if (wordChunk.isNotEmpty() && wordChunk.length + 1 + word.length > maxLen) {
                        out.add(wordChunk.trim())
                        wordChunk = word
                    } else {
                        wordChunk = if (wordChunk.isEmpty()) word else "$wordChunk $word"
                    }
                }
                if (wordChunk.isNotEmpty()) {
                    out.add(wordChunk.trim())
                }
            } else if (current.isEmpty()) {
                current = part
            } else if (current.length + sep.length + part.length <= maxLen) {
                current = "$current$sep$part"
            } else {
                out.add(current.trim())
                current = part
            }
        }
        if (current.isNotEmpty()) {
            out.add(current.trim())
        }
    }

    private fun stripEmojis(text: String): String {
        val out = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            val len = Character.charCount(cp)
            if (!isEmojiCodePoint(cp)) {
                out.appendCodePoint(cp)
            }
            i += len
        }
        return out.toString()
    }

    private fun isEmojiCodePoint(cp: Int): Boolean =
        cp in 0x1F600..0x1F64F ||
            cp in 0x1F300..0x1F5FF ||
            cp in 0x1F680..0x1F6FF ||
            cp in 0x1F700..0x1F77F ||
            cp in 0x1F780..0x1F7FF ||
            cp in 0x1F800..0x1F8FF ||
            cp in 0x1F900..0x1F9FF ||
            cp in 0x1FA00..0x1FA6F ||
            cp in 0x1FA70..0x1FAFF ||
            cp in 0x2600..0x26FF ||
            cp in 0x2700..0x27BF ||
            cp in 0x1F1E6..0x1F1FF
}

/**
 * 4-model LiteRT CPU XNNPack flow-matching TTS pipeline for `Supertone/supertonic-3` (ADR-0016).
 *
 * Uses fixed multi-signature buckets (`b32`, `b64`, `b96`, `b160`), `int32` `text_ids`,
 * adaptive diffusion step budget (`4` steps for short terms `<= 25` chars, `3` steps for sentences),
 * and vocoder last-frame edge replication to avoid ConvNeXt zero-pad tail distortion.
 */
internal class Supertonic3LiteRtTtsPipeline(
    private val modelCache: LiteRtModelCache,
    private val totalSteps: Int = DEFAULT_TOTAL_STEPS,
    private val silenceBetweenChunksSec: Float = DEFAULT_CHUNK_SILENCE_SEC,
    private val random: Random = Random.Default,
) {
    private data class CachedAssets(
        val config: Supertonic3Config,
        val indexer: IntArray,
        val defaultStyle: Supertonic3VoiceStyle,
        val stylesByVoiceName: Map<String, Supertonic3VoiceStyle>,
        val durationPredictorFile: File,
        val textEncoderFile: File,
        val vectorEstimatorFile: File,
        val vocoderFile: File,
        val buckets: List<Int>,
    )

    private val assetsLock = Any()
    private val assetsByDir = mutableMapOf<String, CachedAssets>()

    fun clearAssetCache() {
        synchronized(assetsLock) {
            assetsByDir.clear()
        }
    }

    fun warmUpSessions(
        packDirectory: File,
        buckets: List<Int> = SpeechPackManifest.DEFAULT_BUCKETS,
    ) {
        val assets = loadOrGetAssets(packDirectory, buckets)
        modelCache.getOrLoad(assets.durationPredictorFile)
        modelCache.getOrLoad(assets.textEncoderFile)
        modelCache.getOrLoad(assets.vectorEstimatorFile)
        modelCache.getOrLoad(assets.vocoderFile)
    }

    fun synthesize(
        packDirectory: File,
        text: String,
        language: LanguageCode,
        speechRate: Float,
        voiceId: String?,
        buckets: List<Int> = SpeechPackManifest.DEFAULT_BUCKETS,
        isCancelled: () -> Boolean = { false },
    ): Pair<FloatArray, Int> {
        val langTag = Supertonic3TextProcessor.mapLanguageTag(language)
        val assets = loadOrGetAssets(packDirectory, buckets)
        val maxBucket = assets.buckets.last()
        val initialChunks =
            Supertonic3TextProcessor.chunkText(
                rawText = text,
                langTag = langTag,
                indexer = assets.indexer,
                maxBucketTokens = maxBucket,
            )
        if (initialChunks.isEmpty()) {
            return FloatArray(0) to assets.config.sampleRate
        }
        val style = resolveVoiceStyle(assets, voiceId)
        val safeSpeed = speechRate.coerceIn(0.5f, 2.0f)

        val dpSession = modelCache.getOrLoad(assets.durationPredictorFile)
        val textEncSession = modelCache.getOrLoad(assets.textEncoderFile)
        val vectorEstSession = modelCache.getOrLoad(assets.vectorEstimatorFile)
        val vocoderSession = modelCache.getOrLoad(assets.vocoderFile)

        val pendingChunks = ArrayDeque(initialChunks)
        val chunkWaveforms = ArrayList<FloatArray>(initialChunks.size)
        var totalSamples = 0
        val silenceSamples = (silenceBetweenChunksSec * assets.config.sampleRate).toInt().coerceAtLeast(0)

        while (pendingChunks.isNotEmpty()) {
            if (isCancelled()) {
                return FloatArray(0) to assets.config.sampleRate
            }
            val chunk = pendingChunks.removeFirst()
            if (chunk.none { it.isLetterOrDigit() }) {
                continue
            }

            val encoded =
                Supertonic3TextProcessor.encodeText(
                    rawChunk = chunk,
                    language = language,
                    indexer = assets.indexer,
                )
            if (encoded.mappedContentTokens == 0 || encoded.textIds.isEmpty()) {
                throw LiteRtSpeechFallbackException(
                    "Supertonic 3 không có ký tự hợp lệ cho ngôn ngữ '$langTag' — chuyển sang giọng hệ thống.",
                )
            }
            val tokenCount = encoded.textIds.size
            if (tokenCount > maxBucket) {
                throw LiteRtSpeechFallbackException(
                    "Supertonic 3 vượt giới hạn token ($tokenCount > $maxBucket) cho đoạn '$chunk'.",
                )
            }

            val textBucket = selectBucket(length = tokenCount, buckets = assets.buckets)
            val textSignature = bucketSignature(textBucket)
            val textIdsPadded = padIntTokens(encoded.textIds, textBucket)
            val textMaskPadded = padMask(tokenCount, textBucket)

            // 1. Duration predictor
            val dpOut =
                dpSession.run(
                    signature = textSignature,
                    floatInputs =
                        mapOf(
                            "style_dp" to style.dpData,
                            "text_mask" to textMaskPadded,
                        ),
                    intInputs = mapOf("text_ids" to textIdsPadded),
                )
            val rawDuration =
                dpOut.firstOrNull()
                    ?: throw LiteRtSpeechFallbackException("Supertonic 3 duration_predictor trả về rỗng")
            if (!rawDuration.isFinite() || rawDuration <= 0f) {
                throw LiteRtSpeechFallbackException(
                    "Supertonic 3 duration_predictor trả về độ dài không hợp lệ ($rawDuration)",
                )
            }
            val scaledDurationSec = (rawDuration / safeSpeed).coerceIn(0.05f, MAX_CHUNK_DURATION_SEC)
            val chunkSize = assets.config.chunkSize.coerceAtLeast(1)
            val rawWavSamples = (scaledDurationSec * assets.config.sampleRate.toFloat()).toInt().coerceAtLeast(1)
            val rawLatentLen = ((rawWavSamples + chunkSize - 1) / chunkSize).coerceAtLeast(1)

            // If slow speech rate pushes predicted latent frames beyond maxBucket, split sentence before truncating.
            if (rawLatentLen > maxBucket && chunk.length > 20) {
                val (left, right) = Supertonic3TextProcessor.splitChunkNearMidpoint(chunk)
                if (left.isNotEmpty() && right.isNotEmpty()) {
                    pendingChunks.addFirst(right)
                    pendingChunks.addFirst(left)
                    continue
                }
            }

            val latentLen = rawLatentLen.coerceIn(1, maxBucket)
            val vocBucket = selectBucket(length = latentLen, buckets = assets.buckets)
            val vocSignature = bucketSignature(vocBucket)
            val targetWavSamples = rawWavSamples.coerceIn(1, vocBucket * chunkSize)

            // 2. Text encoder (aligned with vector_estimator bucket)
            val vecBucket = selectBucket(length = maxOf(tokenCount, latentLen), buckets = assets.buckets)
            val vecSignature = bucketSignature(vecBucket)
            val vecTextIds =
                if (vecBucket == textBucket) textIdsPadded else padIntTokens(encoded.textIds, vecBucket)
            val vecTextMask =
                if (vecBucket == textBucket) textMaskPadded else padMask(tokenCount, vecBucket)

            val textEmb =
                textEncSession.run(
                    signature = vecSignature,
                    floatInputs =
                        mapOf(
                            "style_ttl" to style.ttlData,
                            "text_mask" to vecTextMask,
                        ),
                    intInputs = mapOf("text_ids" to vecTextIds),
                )
            if (textEmb.isEmpty()) {
                throw LiteRtSpeechFallbackException("Supertonic 3 text_encoder trả về rỗng")
            }

            // 3. Gaussian noisy latent + flow-matching denoising loop
            val normalizedForSteps = Supertonic3TextProcessor.normalizeChunkForStepBudget(chunk)
            val effectiveSteps = resolveDiffusionSteps(text = normalizedForSteps, defaultSteps = totalSteps)
            val latentDim = assets.config.effectiveLatentDim.coerceAtLeast(1)
            val latentMask = padMask(latentLen, vecBucket)
            var xt =
                sampleBucketedNoisyLatent(
                    latentDim = latentDim,
                    latentLen = latentLen,
                    bucketFrames = vecBucket,
                    latentMask = latentMask,
                    random = random,
                )
            val totalStepArr = floatArrayOf(effectiveSteps.toFloat())
            for (step in 0 until effectiveSteps) {
                if (isCancelled()) {
                    return FloatArray(0) to assets.config.sampleRate
                }
                val currentStepArr = floatArrayOf(step.toFloat())
                val denoised =
                    vectorEstSession.run(
                        signature = vecSignature,
                        floatInputs =
                            mapOf(
                                "current_step" to currentStepArr,
                                "latent_mask" to latentMask,
                                "noisy_latent" to xt,
                                "style_ttl" to style.ttlData,
                                "text_emb" to textEmb,
                                "text_mask" to vecTextMask,
                                "total_step" to totalStepArr,
                            ),
                    )
                if (denoised.isEmpty()) {
                    throw LiteRtSpeechFallbackException(
                        "Supertonic 3 vector_estimator trả về rỗng tại bước $step",
                    )
                }
                xt = denoised
            }

            // 4. Vocoder with last-frame edge replication across [latentLen, vocBucket)
            if (isCancelled()) {
                return FloatArray(0) to assets.config.sampleRate
            }
            val vocoderLatent =
                replicateLastLatentFrame(
                    latent = xt,
                    latentDim = latentDim,
                    latentLen = latentLen,
                    sourceBucketFrames = vecBucket,
                    targetBucketFrames = vocBucket,
                )
            val rawWav =
                vocoderSession.run(
                    signature = vocSignature,
                    floatInputs = mapOf("latent" to vocoderLatent),
                )
            if (rawWav.isEmpty()) {
                throw LiteRtSpeechFallbackException("Supertonic 3 vocoder trả về mảng âm thanh rỗng")
            }

            val sliceLen = targetWavSamples.coerceIn(1, rawWav.size)
            val chunkAudio =
                FloatArray(sliceLen) { idx ->
                    val s = rawWav[idx]
                    if (s.isFinite()) s.coerceIn(-1f, 1f) else 0f
                }
            if (chunkWaveforms.isNotEmpty()) {
                totalSamples += silenceSamples
            }
            totalSamples += chunkAudio.size
            chunkWaveforms.add(chunkAudio)
        }

        if (chunkWaveforms.isEmpty()) {
            return FloatArray(0) to assets.config.sampleRate
        }
        if (chunkWaveforms.size == 1) {
            return chunkWaveforms[0] to assets.config.sampleRate
        }
        val combined = FloatArray(totalSamples)
        var cursor = 0
        chunkWaveforms.forEachIndexed { idx, chunkAudio ->
            if (idx > 0) {
                cursor += silenceSamples
            }
            chunkAudio.copyInto(combined, destinationOffset = cursor)
            cursor += chunkAudio.size
        }
        return combined to assets.config.sampleRate
    }

    private fun resolveVoiceStyle(
        assets: CachedAssets,
        voiceId: String?,
    ): Supertonic3VoiceStyle {
        val key = voiceId?.trim()?.uppercase().orEmpty()
        return assets.stylesByVoiceName[key] ?: assets.defaultStyle
    }

    private fun loadOrGetAssets(
        packDirectory: File,
        requestedBuckets: List<Int>,
    ): CachedAssets {
        val normalizedBuckets = normalizeBuckets(requestedBuckets)
        val key = "${packDirectory.absolutePath}|${normalizedBuckets.joinToString(",")}"
        synchronized(assetsLock) {
            assetsByDir[key]?.let { return it }
        }

        val configFile = requirePackFile(packDirectory, "tts.json")
        val indexerFile = requirePackFile(packDirectory, "unicode_indexer.json")
        val dpFile = requirePackFile(packDirectory, "litert/duration_predictor.tflite")
        val textEncFile = requirePackFile(packDirectory, "litert/text_encoder.tflite")
        val vectorEstFile = requirePackFile(packDirectory, "litert/vector_estimator.tflite")
        val vocoderFile = requirePackFile(packDirectory, "litert/vocoder.tflite")

        val f1File = File(packDirectory, "voice_styles/F1.json")
        val m1File = File(packDirectory, "voice_styles/M1.json")
        val stylesMap = linkedMapOf<String, Supertonic3VoiceStyle>()
        if (f1File.isFile && f1File.length() > 0L) {
            stylesMap["F1"] = Supertonic3VoiceStyle.parseJson(f1File.readText(Charsets.UTF_8))
        }
        if (m1File.isFile && m1File.length() > 0L) {
            stylesMap["M1"] = Supertonic3VoiceStyle.parseJson(m1File.readText(Charsets.UTF_8))
        }
        val defaultStyle =
            stylesMap["F1"]
                ?: stylesMap["M1"]
                ?: throw LiteRtSpeechFallbackException(
                    "Thiếu tệp giọng Supertonic 3 (voice_styles/F1.json hoặc M1.json)",
                )

        val loaded =
            CachedAssets(
                config = Supertonic3Config.parseJson(configFile.readText(Charsets.UTF_8)),
                indexer = Supertonic3TextProcessor.parseUnicodeIndexer(indexerFile.readText(Charsets.UTF_8)),
                defaultStyle = defaultStyle,
                stylesByVoiceName = stylesMap,
                durationPredictorFile = dpFile,
                textEncoderFile = textEncFile,
                vectorEstimatorFile = vectorEstFile,
                vocoderFile = vocoderFile,
                buckets = normalizedBuckets,
            )
        synchronized(assetsLock) {
            if (assetsByDir.isNotEmpty() && key !in assetsByDir) {
                assetsByDir.clear()
            }
            assetsByDir[key] = loaded
        }
        return loaded
    }

    private fun requirePackFile(
        packDir: File,
        relativePath: String,
    ): File {
        val file = File(packDir, relativePath)
        if (!file.isFile || file.length() <= 0L) {
            throw LiteRtSpeechFallbackException("Thiếu tệp Supertonic 3 LiteRT bắt buộc: $relativePath")
        }
        return file
    }

    companion object {
        const val SHORT_TERM_MAX_CHARS = 25
        const val SHORT_TERM_DIFFUSION_STEPS = 4
        const val DEFAULT_TOTAL_STEPS = 3
        const val DEFAULT_CHUNK_SILENCE_SEC = 0.3f
        private const val MAX_CHUNK_DURATION_SEC = 30.0f

        /**
         * Adaptive LiteRT flow-matching step budget: 4 denoising steps for short words/terms
         * (`<= 25` chars) and 3 steps for longer sentences (`> 25` chars), honoring custom overrides.
         */
        fun resolveDiffusionSteps(
            text: String,
            defaultSteps: Int = DEFAULT_TOTAL_STEPS,
        ): Int {
            val safeDefault = defaultSteps.coerceAtLeast(1)
            if (safeDefault != DEFAULT_TOTAL_STEPS) {
                return safeDefault
            }
            val trimmed = text.trim()
            return if (trimmed.length <= SHORT_TERM_MAX_CHARS) {
                SHORT_TERM_DIFFUSION_STEPS
            } else {
                safeDefault
            }
        }

        internal fun normalizeBuckets(buckets: List<Int>): List<Int> {
            val clean = buckets.filter { it > 0 }.distinct().sorted()
            return clean.ifEmpty { SpeechPackManifest.DEFAULT_BUCKETS }
        }

        internal fun selectBucket(
            length: Int,
            buckets: List<Int> = SpeechPackManifest.DEFAULT_BUCKETS,
        ): Int {
            val sorted = normalizeBuckets(buckets)
            return sorted.firstOrNull { it >= length } ?: sorted.last()
        }

        internal fun bucketSignature(bucket: Int): String = "b$bucket"

        internal fun padIntTokens(
            tokens: IntArray,
            bucketSize: Int,
        ): IntArray {
            val out = IntArray(bucketSize)
            val copyLen = minOf(tokens.size, bucketSize)
            tokens.copyInto(destination = out, destinationOffset = 0, startIndex = 0, endIndex = copyLen)
            return out
        }

        internal fun padMask(
            validLen: Int,
            bucketSize: Int,
        ): FloatArray {
            val out = FloatArray(bucketSize)
            val activeLen = validLen.coerceIn(0, bucketSize)
            for (i in 0 until activeLen) {
                out[i] = 1f
            }
            return out
        }

        internal fun sampleBucketedNoisyLatent(
            latentDim: Int,
            latentLen: Int,
            bucketFrames: Int,
            latentMask: FloatArray,
            random: Random = Random.Default,
        ): FloatArray {
            val out = FloatArray(latentDim * bucketFrames)
            val activeFrames = latentLen.coerceIn(0, bucketFrames)
            var cachedPair = false
            var spareNormal = 0f
            for (d in 0 until latentDim) {
                val rowBase = d * bucketFrames
                for (t in 0 until activeFrames) {
                    val sample =
                        if (cachedPair) {
                            cachedPair = false
                            spareNormal
                        } else {
                            val u1 = random.nextDouble().coerceAtLeast(1e-7)
                            val u2 = random.nextDouble()
                            val mag = sqrt(-2.0 * ln(u1))
                            val angle = 2.0 * PI * u2
                            spareNormal = (mag * sin(angle)).toFloat()
                            cachedPair = true
                            (mag * cos(angle)).toFloat()
                        }
                    out[rowBase + t] = sample * latentMask[t]
                }
            }
            return out
        }

        /**
         * Replicates the final valid latent frame (`latentLen - 1`) across unused padding frames
         * `[latentLen, targetBucketFrames)` for every latent channel so the FP16 ConvNeXt vocoder
         * never produces zero-padding clicks or clipped tails.
         */
        internal fun replicateLastLatentFrame(
            latent: FloatArray,
            latentDim: Int,
            latentLen: Int,
            sourceBucketFrames: Int,
            targetBucketFrames: Int,
        ): FloatArray {
            val out = FloatArray(latentDim * targetBucketFrames)
            if (latentLen <= 0 || sourceBucketFrames <= 0 || targetBucketFrames <= 0) {
                return out
            }
            val validFrames = minOf(latentLen, sourceBucketFrames, targetBucketFrames)
            val lastValidIdx = (validFrames - 1).coerceAtLeast(0)
            for (d in 0 until latentDim) {
                val srcBase = d * sourceBucketFrames
                val dstBase = d * targetBucketFrames
                if (srcBase + validFrames > latent.size) break
                for (t in 0 until validFrames) {
                    out[dstBase + t] = latent[srcBase + t]
                }
                if (validFrames < targetBucketFrames) {
                    val edgeValue = latent[srcBase + lastValidIdx]
                    for (t in validFrames until targetBucketFrames) {
                        out[dstBase + t] = edgeValue
                    }
                }
            }
            return out
        }

        internal fun hasRequiredAssets(packDirectory: File): Boolean {
            if (!packDirectory.isDirectory) return false
            val required =
                listOf(
                    "tts.json",
                    "unicode_indexer.json",
                    "litert/duration_predictor.tflite",
                    "litert/text_encoder.tflite",
                    "litert/vector_estimator.tflite",
                    "litert/vocoder.tflite",
                )
            if (!required.all { rel -> File(packDirectory, rel).let { it.isFile && it.length() > 0L } }) {
                return false
            }
            val hasF1 = File(packDirectory, "voice_styles/F1.json").let { it.isFile && it.length() > 0L }
            val hasM1 = File(packDirectory, "voice_styles/M1.json").let { it.isFile && it.length() > 0L }
            return hasF1 || hasM1
        }
    }
}
