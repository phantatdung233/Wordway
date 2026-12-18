package com.wordway.android.platform

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Looper
import android.util.Log
import com.wordway.shared.core.LanguageCode
import com.wordway.shared.core.speech.NeuralTtsRunner
import com.wordway.shared.core.speech.ResolvedSpeechPack
import com.wordway.shared.core.speech.SpeechPackManifest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.tanh

private const val LITERT_SPEECH_LOG_TAG = "WordwayLiteRtSpeech"
private const val AUDIO_PLAYBACK_DRAIN_POLL_MS = 15L
private const val AUDIO_PLAYBACK_DRAIN_GRACE_MS = 500L
private const val AUDIO_PLAYBACK_TAIL_STALL_MS = 90L
private const val STATIC_AUDIO_MAX_SECONDS = 3
private const val DEFAULT_PCM_LRU_MAX_ENTRIES = 28
private const val DEFAULT_PCM_LRU_MAX_BYTES = 16L * 1024L * 1024L

internal fun logLiteRtSpeechWarning(
    message: String,
    error: Throwable? = null,
) {
    runCatching {
        if (error != null) {
            Log.w(LITERT_SPEECH_LOG_TAG, message, error)
        } else {
            Log.w(LITERT_SPEECH_LOG_TAG, message)
        }
    }
}

interface PcmAudioPlayer {
    fun play(
        samples: FloatArray,
        sampleRateHz: Int,
    ): Boolean

    fun playPcm16(
        pcm16: ShortArray,
        sampleRateHz: Int,
    ): Boolean =
        play(
            samples = FloatArray(pcm16.size) { idx -> pcm16[idx].toFloat() / Short.MAX_VALUE.toFloat() },
            sampleRateHz = sampleRateHz,
        )

    fun stop()
}

data class ResolvedSpeechModelFiles(
    val manifest: SpeechPackManifest,
    val modelFiles: List<File>,
    val tokensFile: File?,
)

object SpeechManifestLoader {
    fun loadAndValidate(
        packDirectory: File,
        expectedPackId: String? = null,
    ): ResolvedSpeechModelFiles? {
        if (!packDirectory.isDirectory) return null
        val canonicalRoot =
            try {
                packDirectory.canonicalFile
            } catch (err: Throwable) {
                logLiteRtSpeechWarning(
                    "Không truy cập được thư mục gói speech (${packDirectory.path}): ${err.message}",
                    err,
                )
                return null
            }
        val canonicalPrefix = canonicalRoot.path + File.separator
        val manifestFile = File(canonicalRoot, SpeechPackManifest.MANIFEST_FILE_NAME)
        if (!manifestFile.isFile || manifestFile.length() <= 0L) {
            return null
        }
        val rawJson =
            try {
                manifestFile.readText(Charsets.UTF_8)
            } catch (err: Throwable) {
                logLiteRtSpeechWarning("Không đọc được ${manifestFile.path}: ${err.message}", err)
                return null
            }
        val manifest =
            SpeechPackManifest.parseJson(
                raw = rawJson,
                expectedPackId = expectedPackId,
            ) ?: return null

        val resolvedModels = mutableListOf<File>()
        for (relativePath in manifest.orderedModelFiles) {
            val candidate = resolveContainedFile(canonicalRoot, canonicalPrefix, relativePath) ?: return null
            if (!candidate.isFile || candidate.length() <= 0L) {
                return null
            }
            resolvedModels.add(candidate)
        }
        if (resolvedModels.isEmpty()) return null

        val resolvedTokens =
            manifest.tokensFile?.let { rawTokens ->
                val candidate = resolveContainedFile(canonicalRoot, canonicalPrefix, rawTokens) ?: return null
                if (!candidate.isFile || candidate.length() <= 0L) return null
                candidate
            }

        return ResolvedSpeechModelFiles(
            manifest = manifest,
            modelFiles = resolvedModels,
            tokensFile = resolvedTokens,
        )
    }

    private fun resolveContainedFile(
        canonicalRoot: File,
        canonicalPrefix: String,
        relativePath: String,
    ): File? {
        val canonicalFile =
            try {
                File(canonicalRoot, relativePath).canonicalFile
            } catch (err: Throwable) {
                logLiteRtSpeechWarning("Không chuẩn hóa được đường dẫn $relativePath: ${err.message}", err)
                return null
            }
        if (!canonicalFile.path.startsWith(canonicalPrefix)) return null
        return canonicalFile
    }
}

internal fun findSpeechModelFile(
    packDirectory: File,
    manifest: SpeechPackManifest,
    keyword: String,
): File? {
    val canonicalRoot =
        try {
            packDirectory.canonicalFile
        } catch (err: Throwable) {
            logLiteRtSpeechWarning("Không đọc được thư mục gói (${packDirectory.path}): ${err.message}", err)
            return null
        }
    val canonicalPrefix = canonicalRoot.path + File.separator
    val matchedRelativePath =
        manifest.orderedModelFiles.firstOrNull { relativePath ->
            File(relativePath).name.contains(keyword, ignoreCase = true)
        } ?: return null
    val candidate =
        try {
            File(canonicalRoot, matchedRelativePath).canonicalFile
        } catch (err: Throwable) {
            logLiteRtSpeechWarning("Không giải quyết được tệp '$matchedRelativePath': ${err.message}", err)
            return null
        }
    if (!candidate.path.startsWith(canonicalPrefix)) return null
    return candidate.takeIf { it.isFile && it.length() > 0L }
}

internal fun awaitAudioTrackPlaybackDrain(
    totalFrames: Int,
    sampleRateHz: Int,
    isStopped: () -> Boolean,
    readPlaybackHeadFrames: () -> Int,
    nowMs: () -> Long = System::currentTimeMillis,
    sleepMs: (Long) -> Unit = Thread::sleep,
    pollIntervalMs: Long = AUDIO_PLAYBACK_DRAIN_POLL_MS,
    extraTimeoutMs: Long = AUDIO_PLAYBACK_DRAIN_GRACE_MS,
): Boolean {
    if (totalFrames <= 0 || sampleRateHz <= 0) return true
    val startMs = nowMs()
    val durationMs = ((totalFrames.toLong() * 1_000L) / sampleRateHz.toLong()).coerceAtLeast(1L)
    val deadlineMs = startMs + durationMs + extraTimeoutMs
    var lastHeadFrames = 0
    var lastProgressAtMs = startMs
    while (!isStopped()) {
        val playedFrames = readPlaybackHeadFrames().coerceAtLeast(0)
        if (playedFrames >= totalFrames) {
            return true
        }
        val now = nowMs()
        if (playedFrames > lastHeadFrames) {
            lastHeadFrames = playedFrames
            lastProgressAtMs = now
        } else if (lastHeadFrames > 0 &&
            now >= startMs + durationMs &&
            (now - lastProgressAtMs) >= AUDIO_PLAYBACK_TAIL_STALL_MS
        ) {
            return true
        }
        val remainingMs = deadlineMs - now
        if (remainingMs <= 0L) {
            return false
        }
        val stepMs = minOf(pollIntervalMs, remainingMs)
        try {
            sleepMs(stepMs)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            return false
        }
    }
    return false
}

/**
 * Real Android `AudioTrack` PCM player for synthesized LiteRT TTS waveforms (`[-1f, 1f]` mono float).
 */
class AndroidAudioTrackPlayer : PcmAudioPlayer {
    private val lock = Any()
    private val playbackGen = AtomicLong(0L)
    private var activeTrack: AudioTrack? = null
    private val stopExecutor =
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "WordwayAudioTrackStop").apply { isDaemon = true }
        }

    override fun play(
        samples: FloatArray,
        sampleRateHz: Int,
    ): Boolean {
        if (samples.isEmpty() ||
            sampleRateHz !in SpeechPackManifest.MIN_SAMPLE_RATE_HZ..SpeechPackManifest.MAX_SAMPLE_RATE_HZ
        ) {
            return false
        }
        val conditioned = conditionTtsToPcm16(samples = samples, sampleRateHz = sampleRateHz)
        return playPcm16(pcm16 = conditioned, sampleRateHz = sampleRateHz)
    }

    override fun playPcm16(
        pcm16: ShortArray,
        sampleRateHz: Int,
    ): Boolean {
        if (pcm16.isEmpty() ||
            sampleRateHz !in SpeechPackManifest.MIN_SAMPLE_RATE_HZ..SpeechPackManifest.MAX_SAMPLE_RATE_HZ
        ) {
            return false
        }
        val myGen = playbackGen.incrementAndGet()
        stopActiveTrackOnly()
        val paddedPcm = padPcm16SilenceEdges(pcm16 = pcm16, sampleRateHz = sampleRateHz)

        val attributes =
            AudioAttributes
                .Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build()
        val format =
            AudioFormat
                .Builder()
                .setSampleRate(sampleRateHz)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .build()

        val streamed =
            playStreamTrack(
                pcm16 = paddedPcm,
                sampleRateHz = sampleRateHz,
                attributes = attributes,
                format = format,
                generation = myGen,
            )
        if (streamed || playbackGen.get() != myGen) {
            return streamed
        }
        val allowStaticFallback = paddedPcm.size <= sampleRateHz * STATIC_AUDIO_MAX_SECONDS
        if (allowStaticFallback) {
            val staticResult =
                playStaticTrack(
                    pcm16 = paddedPcm,
                    sampleRateHz = sampleRateHz,
                    attributes = attributes,
                    format = format,
                    generation = myGen,
                )
            if (staticResult != null) {
                return staticResult
            }
        }
        return false
    }

    private fun playStaticTrack(
        pcm16: ShortArray,
        sampleRateHz: Int,
        attributes: AudioAttributes,
        format: AudioFormat,
        generation: Long,
    ): Boolean? {
        val pcmBytes = pcm16.size * 2
        val track =
            try {
                AudioTrack
                    .Builder()
                    .setAudioAttributes(attributes)
                    .setAudioFormat(format)
                    .setBufferSizeInBytes(pcmBytes)
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .build()
            } catch (err: Throwable) {
                logLiteRtSpeechWarning("Khởi tạo AudioTrack MODE_STATIC lỗi: ${err.message}", err)
                return null
            }

        if (track.state == AudioTrack.STATE_UNINITIALIZED) {
            runCatching { track.release() }
            return null
        }

        synchronized(lock) {
            if (playbackGen.get() != generation) {
                runCatching { track.release() }
                return false
            }
            activeTrack = track
        }
        return try {
            val written = track.write(pcm16, 0, pcm16.size)
            if (written <= 0 || track.state != AudioTrack.STATE_INITIALIZED || playbackGen.get() != generation) {
                return false
            }
            track.play()
            awaitAudioTrackPlaybackDrain(
                totalFrames = written,
                sampleRateHz = sampleRateHz,
                isStopped = { playbackGen.get() != generation },
                readPlaybackHeadFrames = { runCatching { track.playbackHeadPosition }.getOrDefault(written) },
            )
            if (playbackGen.get() == generation) {
                runCatching { track.stop() }
            }
            written > 0
        } catch (err: Throwable) {
            logLiteRtSpeechWarning("AudioTrack MODE_STATIC phát PCM ${sampleRateHz}Hz gặp lỗi: ${err.message}", err)
            false
        } finally {
            synchronized(lock) {
                if (activeTrack === track) {
                    activeTrack = null
                }
            }
            runCatching { track.release() }
        }
    }

    private fun playStreamTrack(
        pcm16: ShortArray,
        sampleRateHz: Int,
        attributes: AudioAttributes,
        format: AudioFormat,
        generation: Long,
    ): Boolean {
        val minBufBytes =
            AudioTrack.getMinBufferSize(
                sampleRateHz,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
            )
        if (minBufBytes <= 0) return false
        val bufferBytes = maxOf(minBufBytes * 2, pcm16.size * 2, 65_536).coerceAtMost(256 * 1024)
        val track =
            try {
                AudioTrack
                    .Builder()
                    .setAudioAttributes(attributes)
                    .setAudioFormat(format)
                    .setBufferSizeInBytes(bufferBytes)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()
            } catch (err: Throwable) {
                logLiteRtSpeechWarning("Khởi tạo AudioTrack MODE_STREAM lỗi: ${err.message}", err)
                return false
            }

        if (track.state != AudioTrack.STATE_INITIALIZED) {
            runCatching { track.release() }
            return false
        }

        synchronized(lock) {
            if (playbackGen.get() != generation) {
                runCatching { track.release() }
                return false
            }
            activeTrack = track
        }
        return try {
            var offset = 0
            val chunkShorts = 4096
            val prefillTarget = minOf(bufferBytes / 2, pcm16.size)
            while (offset < prefillTarget && playbackGen.get() == generation) {
                val count = minOf(chunkShorts, prefillTarget - offset)
                val written = track.write(pcm16, offset, count)
                if (written <= 0) break
                offset += written
            }
            if (playbackGen.get() == generation && offset > 0) {
                track.play()
            }
            while (offset < pcm16.size && playbackGen.get() == generation) {
                val count = minOf(chunkShorts, pcm16.size - offset)
                val written = track.write(pcm16, offset, count)
                if (written <= 0) break
                offset += written
            }
            if (playbackGen.get() == generation && offset > 0) {
                awaitAudioTrackPlaybackDrain(
                    totalFrames = offset,
                    sampleRateHz = sampleRateHz,
                    isStopped = { playbackGen.get() != generation },
                    readPlaybackHeadFrames = { runCatching { track.playbackHeadPosition }.getOrDefault(offset) },
                )
            }
            if (playbackGen.get() == generation) {
                runCatching { track.stop() }
            }
            offset > 0
        } catch (err: Throwable) {
            logLiteRtSpeechWarning("AudioTrack phát PCM ${sampleRateHz}Hz gặp lỗi: ${err.message}", err)
            false
        } finally {
            synchronized(lock) {
                if (activeTrack === track) {
                    activeTrack = null
                }
            }
            runCatching { track.release() }
        }
    }

    override fun stop() {
        val stopGen = playbackGen.incrementAndGet()
        val isMainThread =
            runCatching {
                Looper.getMainLooper()?.thread === Thread.currentThread()
            }.getOrDefault(false)
        if (isMainThread) {
            stopExecutor.execute {
                stopActiveTrackOnly(targetGen = stopGen)
            }
        } else {
            stopActiveTrackOnly(targetGen = stopGen)
        }
    }

    private fun stopActiveTrackOnly(targetGen: Long? = null) {
        val track =
            synchronized(lock) {
                if (targetGen != null && playbackGen.get() != targetGen) {
                    null
                } else {
                    activeTrack
                }
            }
        if (track != null) {
            runCatching { track.setVolume(0f) }
            runCatching { track.pause() }
            runCatching { track.flush() }
            runCatching { track.stop() }
        }
    }
}

private fun centerAndFindPeak(samples: FloatArray): Pair<FloatArray, Float> {
    var sum = 0.0
    var validCount = 0
    for (s in samples) {
        if (s.isFinite()) {
            sum += s.toDouble()
            validCount++
        }
    }
    val mean = if (validCount > 0) (sum / validCount.toDouble()).toFloat() else 0f
    val centered = FloatArray(samples.size)
    var peak = 0f
    for (i in samples.indices) {
        val raw = samples[i]
        val clean = if (raw.isFinite()) raw - mean else 0f
        centered[i] = clean
        val absVal = abs(clean)
        if (absVal > peak) {
            peak = absVal
        }
    }
    return centered to peak
}

/**
 * Conditions raw neural TTS waveforms (DC removal, 0.78f peak headroom + tanh soft clip guard,
 * smooth cosine fade-in/out) preserving exact frame count for caching and test contracts.
 */
internal fun conditionTtsToPcm16(
    samples: FloatArray,
    sampleRateHz: Int,
): ShortArray {
    if (samples.isEmpty()) return ShortArray(0)
    val safeRate =
        sampleRateHz.coerceIn(
            SpeechPackManifest.MIN_SAMPLE_RATE_HZ,
            SpeechPackManifest.MAX_SAMPLE_RATE_HZ,
        )
    val (centered, peak) = centerAndFindPeak(samples)

    val gain = if (peak > 0.78f) 0.78f / peak else 1f
    val fadeInSamples = minOf(centered.size / 4, (safeRate * 10L / 1_000L).toInt())
    val fadeOutSamples = minOf(centered.size / 4, (safeRate * 14L / 1_000L).toInt())

    val out = ShortArray(centered.size)
    for (i in centered.indices) {
        var sample = centered[i] * gain
        if (fadeInSamples > 0 && i < fadeInSamples) {
            val w = 0.5f * (1f - cos(PI * (i + 1).toDouble() / fadeInSamples.toDouble()).toFloat())
            sample *= w
        }
        val distFromEnd = centered.size - 1 - i
        if (fadeOutSamples > 0 && distFromEnd < fadeOutSamples) {
            val w = 0.5f * (1f - cos(PI * (distFromEnd + 1).toDouble() / fadeOutSamples.toDouble()).toFloat())
            sample *= w
        }
        val limited = if (abs(sample) > 0.90f) tanh(sample.toDouble()).toFloat() else sample
        val clamped = limited.coerceIn(-1f, 1f)
        out[i] = (clamped * Short.MAX_VALUE.toFloat()).roundToInt().toShort()
    }
    return out
}

/**
 * Pads 25 ms leading silence and 60 ms trailing silence around 16-bit PCM speech so Android's
 * AudioFlinger mixer/resampler starts and drains cleanly without hardware pops or tail crackle.
 */
internal fun padPcm16SilenceEdges(
    pcm16: ShortArray,
    sampleRateHz: Int,
): ShortArray {
    if (pcm16.isEmpty()) return pcm16
    val safeRate =
        sampleRateHz.coerceIn(
            SpeechPackManifest.MIN_SAMPLE_RATE_HZ,
            SpeechPackManifest.MAX_SAMPLE_RATE_HZ,
        )
    val leadZeros = (safeRate * 25L / 1_000L).toInt().coerceAtLeast(1)
    val trailZeros = (safeRate * 60L / 1_000L).toInt().coerceAtLeast(1)
    val padded = ShortArray(leadZeros + pcm16.size + trailZeros)
    pcm16.copyInto(destination = padded, destinationOffset = leadZeros)
    return padded
}

internal data class TtsCacheKey(
    val packId: String,
    val languageIso: String,
    val voiceId: String,
    val rateBucket: Int,
    val normalizedText: String,
)

internal class CachedPcmAudio(
    val samples: ShortArray,
    val sampleRateHz: Int,
) {
    val byteSize: Long
        get() = samples.size.toLong() * 2L
}

internal class TtsPcmLruCache(
    private val maxEntries: Int = DEFAULT_PCM_LRU_MAX_ENTRIES,
    private val maxTotalBytes: Long = DEFAULT_PCM_LRU_MAX_BYTES,
) {
    private val lock = Any()
    private val entries = LinkedHashMap<TtsCacheKey, CachedPcmAudio>(maxEntries + 1, 0.75f, true)
    private var totalBytes: Long = 0L

    fun get(key: TtsCacheKey): CachedPcmAudio? = synchronized(lock) { entries[key] }

    fun put(
        key: TtsCacheKey,
        audio: CachedPcmAudio,
    ) {
        if (audio.samples.isEmpty() || audio.byteSize > maxTotalBytes) return
        synchronized(lock) {
            entries.remove(key)?.let { previous ->
                totalBytes = (totalBytes - previous.byteSize).coerceAtLeast(0L)
            }
            entries[key] = audio
            totalBytes += audio.byteSize
            val iterator = entries.entries.iterator()
            while ((entries.size > maxEntries || totalBytes > maxTotalBytes) && iterator.hasNext()) {
                val eldest = iterator.next()
                totalBytes = (totalBytes - eldest.value.byteSize).coerceAtLeast(0L)
                iterator.remove()
            }
        }
    }

    fun clear() {
        synchronized(lock) {
            entries.clear()
            totalBytes = 0L
        }
    }

    internal fun entryCount(): Int = synchronized(lock) { entries.size }

    internal fun totalBytesUsed(): Long = synchronized(lock) { totalBytes }
}

/**
 * Android LiteRT neural TTS runner executing the 4-model flow-matching `Supertonic 3` pipeline
 * on CPU XNNPack ([LiteRtModelLoader] + [PcmAudioPlayer], ADR-0016).
 */
class AndroidLiteRtTtsRunner(
    modelLoader: LiteRtModelLoader = AndroidLiteRtModelLoader(),
    private val audioPlayer: PcmAudioPlayer = AndroidAudioTrackPlayer(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val shouldEvictAfterTurn: () -> Boolean = { false },
) : NeuralTtsRunner {
    private data class ValidatedPackCacheEntry(
        val packId: String,
        val directoryPath: String,
        val manifestLastModified: Long,
        val manifestLength: Long,
        val resolved: ResolvedSpeechModelFiles,
        val hasRequiredAssets: Boolean,
    )

    private val modelCache = LiteRtModelCache(modelLoader)
    private val supertonicPipeline = Supertonic3LiteRtTtsPipeline(modelCache = modelCache)
    private val activeGeneration = AtomicLong(0L)
    private val stopGeneration = AtomicLong(0L)
    private val synthesisMutex = Mutex()
    private val playbackMutex = Mutex()
    private val pcmCache = TtsPcmLruCache()
    private val inFlightSynthesis = ConcurrentHashMap<TtsCacheKey, CompletableDeferred<CachedPcmAudio?>>()
    private val urgentSpeakCount = MutableStateFlow(0)
    private val manifestLock = Any()
    private var cachedPackValidation: ValidatedPackCacheEntry? = null

    internal fun cachedPcmCount(): Int = pcmCache.entryCount()

    fun supportsPack(pack: ResolvedSpeechPack): Boolean {
        val dir = File(pack.directoryPath)
        val validated = resolveValidatedPack(pack, dir) ?: return false
        return validated.hasRequiredAssets
    }

    private fun resolveValidatedPack(
        pack: ResolvedSpeechPack,
        packDir: File,
    ): ValidatedPackCacheEntry? {
        val manifestFile = File(packDir, SpeechPackManifest.MANIFEST_FILE_NAME)
        val lastMod = runCatching { manifestFile.lastModified() }.getOrDefault(0L)
        val length = runCatching { manifestFile.length() }.getOrDefault(0L)
        synchronized(manifestLock) {
            val cached = cachedPackValidation
            if (cached != null &&
                cached.packId == pack.packId &&
                cached.directoryPath == pack.directoryPath &&
                cached.manifestLastModified == lastMod &&
                cached.manifestLength == length &&
                length > 0L
            ) {
                return cached
            }
        }
        val resolved =
            SpeechManifestLoader.loadAndValidate(
                packDirectory = packDir,
                expectedPackId = pack.packId,
            ) ?: return null
        val hasAssets = Supertonic3LiteRtTtsPipeline.hasRequiredAssets(packDir)
        val entry =
            ValidatedPackCacheEntry(
                packId = pack.packId,
                directoryPath = pack.directoryPath,
                manifestLastModified = lastMod,
                manifestLength = length,
                resolved = resolved,
                hasRequiredAssets = hasAssets,
            )
        synchronized(manifestLock) {
            cachedPackValidation = entry
        }
        return entry
    }

    private fun clearManifestCache() {
        synchronized(manifestLock) {
            cachedPackValidation = null
        }
    }

    private fun buildCacheKey(
        packId: String,
        language: LanguageCode,
        voiceId: String?,
        speechRate: Float,
        cleanedText: String,
    ): TtsCacheKey =
        TtsCacheKey(
            packId = packId,
            languageIso = language.isoCode,
            voiceId = voiceId?.trim()?.uppercase().orEmpty(),
            rateBucket = (speechRate.coerceIn(0.5f, 2.0f) * 100f).roundToInt(),
            normalizedText = cleanedText,
        )

    suspend fun warmUpSessions(pack: ResolvedSpeechPack) {
        withContext(ioDispatcher) {
            if (!isActive) return@withContext
            try {
                val packDir = File(pack.directoryPath)
                val validated = resolveValidatedPack(pack, packDir) ?: return@withContext
                if (!validated.hasRequiredAssets) return@withContext
                synthesisMutex.withLock {
                    supertonicPipeline.warmUpSessions(
                        packDirectory = packDir,
                        buckets = validated.resolved.manifest.buckets,
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (err: Throwable) {
                logLiteRtSpeechWarning("LiteRT TTS warmup bỏ qua (${pack.packId}): ${err.message}", err)
            }
        }
    }

    suspend fun prewarm(
        pack: ResolvedSpeechPack,
        text: String,
        language: LanguageCode,
        speechRate: Float,
        voiceId: String?,
    ) {
        val cleanedText = text.trim()
        if (cleanedText.isEmpty() || language == LanguageCode.ZH) return
        val myStopGen = stopGeneration.get()
        val cacheKey = buildCacheKey(pack.packId, language, voiceId, speechRate, cleanedText)
        if (pcmCache.get(cacheKey) != null) return

        urgentSpeakCount.first { it == 0 }
        if (stopGeneration.get() != myStopGen || pcmCache.get(cacheKey) != null) return

        val deferred = CompletableDeferred<CachedPcmAudio?>()
        if (inFlightSynthesis.putIfAbsent(cacheKey, deferred) != null) {
            return
        }

        var completedResult: CachedPcmAudio? = null
        try {
            withContext(ioDispatcher) {
                if (stopGeneration.get() != myStopGen || !isActive) return@withContext
                try {
                    val packDir = File(pack.directoryPath)
                    val validated = resolveValidatedPack(pack, packDir) ?: return@withContext
                    if (!validated.hasRequiredAssets) return@withContext
                    synthesisMutex.withLock {
                        if (stopGeneration.get() != myStopGen || !isActive) return@withLock
                        pcmCache.get(cacheKey)?.let { cached ->
                            completedResult = cached
                            return@withLock
                        }
                        val (waveform, sampleRateHz) =
                            supertonicPipeline.synthesize(
                                packDirectory = packDir,
                                text = cleanedText,
                                language = language,
                                speechRate = speechRate,
                                voiceId = voiceId,
                                buckets = validated.resolved.manifest.buckets,
                                isCancelled = { stopGeneration.get() != myStopGen || !isActive },
                            )
                        if (stopGeneration.get() == myStopGen && isActive && waveform.isNotEmpty()) {
                            val encoded =
                                CachedPcmAudio(
                                    samples = conditionTtsToPcm16(waveform, sampleRateHz),
                                    sampleRateHz = sampleRateHz,
                                )
                            pcmCache.put(cacheKey, encoded)
                            completedResult = encoded
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (err: Throwable) {
                    logLiteRtSpeechWarning(
                        "LiteRT TTS prewarm bỏ qua (${pack.packId}, ${language.isoCode}): ${err.message}",
                        err,
                    )
                }
            }
        } finally {
            inFlightSynthesis.remove(cacheKey, deferred)
            deferred.complete(completedResult)
        }
    }

    override suspend fun prefetch(
        pack: ResolvedSpeechPack,
        text: String,
        language: LanguageCode,
        speechRate: Float,
        voiceId: String?,
    ) {
        prewarm(
            pack = pack,
            text = text,
            language = language,
            speechRate = speechRate,
            voiceId = voiceId,
        )
    }

    override suspend fun speak(
        pack: ResolvedSpeechPack,
        text: String,
        language: LanguageCode,
        speechRate: Float,
        voiceId: String?,
    ) {
        val cleanedText = text.trim()
        if (cleanedText.isEmpty()) return
        val myGen = activeGeneration.incrementAndGet()
        val cacheKey = buildCacheKey(pack.packId, language, voiceId, speechRate, cleanedText)

        withContext(ioDispatcher) {
            audioPlayer.stop()
            val packDir = File(pack.directoryPath)
            val validated =
                resolveValidatedPack(pack, packDir)
                    ?: throw LiteRtSpeechFallbackException(
                        "Manifest hoặc tệp LiteRT của gói '${pack.packId}' không hợp lệ.",
                    )
            try {
                if (activeGeneration.get() != myGen || !isActive) {
                    return@withContext
                }
                val fromCache = pcmCache.get(cacheKey)
                val coalesced =
                    if (fromCache == null) {
                        inFlightSynthesis[cacheKey]?.await()?.also {
                            if (activeGeneration.get() != myGen || !isActive) {
                                return@withContext
                            }
                        }
                    } else {
                        null
                    }
                val readyAudio =
                    fromCache
                        ?: coalesced
                        ?: pcmCache.get(cacheKey)
                        ?: run {
                            if (!validated.hasRequiredAssets) {
                                throw LiteRtSpeechFallbackException(
                                    "Gói '${pack.packId}' thiếu đủ 4 mô hình/cấu hình Supertonic 3 LiteRT.",
                                )
                            }
                            urgentSpeakCount.update { it + 1 }
                            try {
                                synthesisMutex.withLock {
                                    if (activeGeneration.get() != myGen || !isActive) {
                                        return@withLock null
                                    }
                                    pcmCache.get(cacheKey)?.let { return@withLock it }
                                    val (waveform, sampleRateHz) =
                                        supertonicPipeline.synthesize(
                                            packDirectory = packDir,
                                            text = cleanedText,
                                            language = language,
                                            speechRate = speechRate,
                                            voiceId = voiceId,
                                            buckets = validated.resolved.manifest.buckets,
                                            isCancelled = { activeGeneration.get() != myGen || !isActive },
                                        )
                                    if (activeGeneration.get() != myGen || !isActive) {
                                        return@withLock null
                                    }
                                    if (waveform.isEmpty()) {
                                        throw LiteRtSpeechFallbackException(
                                            "Supertonic 3 không tạo ra mẫu âm thanh cho gói '${validated.resolved.manifest.packId}'.",
                                        )
                                    }
                                    val encoded =
                                        CachedPcmAudio(
                                            samples = conditionTtsToPcm16(waveform, sampleRateHz),
                                            sampleRateHz = sampleRateHz,
                                        )
                                    pcmCache.put(cacheKey, encoded)
                                    encoded
                                }
                            } finally {
                                urgentSpeakCount.update { (it - 1).coerceAtLeast(0) }
                            }
                        }

                if (readyAudio == null || activeGeneration.get() != myGen || !isActive) {
                    return@withContext
                }
                val played =
                    playbackMutex.withLock {
                        if (activeGeneration.get() != myGen || !isActive) {
                            return@withLock null
                        }
                        audioPlayer.playPcm16(
                            pcm16 = readyAudio.samples,
                            sampleRateHz = readyAudio.sampleRateHz,
                        )
                    } ?: return@withContext
                if (!played && activeGeneration.get() == myGen) {
                    throw LiteRtSpeechFallbackException(
                        "AudioTrack không thể phát âm thanh ${readyAudio.sampleRateHz}Hz từ gói '${pack.packId}'.",
                    )
                }
            } catch (cancelled: CancellationException) {
                if (activeGeneration.compareAndSet(myGen, myGen + 1L)) {
                    audioPlayer.stop()
                }
                throw cancelled
            } catch (fallback: LiteRtSpeechFallbackException) {
                logLiteRtSpeechWarning("LiteRT TTS fallback (${pack.packId}): ${fallback.message}", fallback)
                throw fallback
            } catch (err: Throwable) {
                val detail =
                    "LiteRT TTS lỗi (${pack.packId}): ${err.javaClass.simpleName}: ${err.message ?: "không rõ nguyên nhân"}"
                logLiteRtSpeechWarning(detail, err)
                clearManifestCache()
                modelCache.evictAll()
                supertonicPipeline.clearAssetCache()
                throw LiteRtSpeechFallbackException(detail, err)
            } finally {
                if (shouldEvictAfterTurn()) {
                    modelCache.evictAll()
                }
            }
        }
    }

    override fun stop() {
        activeGeneration.incrementAndGet()
        stopGeneration.incrementAndGet()
        cancelAllInFlightPrewarms()
        audioPlayer.stop()
    }

    override fun evictSessions() {
        activeGeneration.incrementAndGet()
        stopGeneration.incrementAndGet()
        cancelAllInFlightPrewarms()
        audioPlayer.stop()
        modelCache.evictAll()
        pcmCache.clear()
        clearManifestCache()
    }

    private fun cancelAllInFlightPrewarms() {
        val snapshot = inFlightSynthesis.entries.toList()
        snapshot.forEach { (key, deferred) ->
            if (inFlightSynthesis.remove(key, deferred)) {
                deferred.complete(null)
            }
        }
    }
}
