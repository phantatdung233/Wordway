package com.wordway.android.platform

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AutomaticGainControl
import androidx.core.content.ContextCompat
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

enum class AudioCaptureAvailability {
    READY,
    PERMISSION_REQUIRED,
    UNAVAILABLE,
}

data class AudioRecordingResult(
    val audioUri: String?,
    val durationMs: Long,
    val usedLiveMic: Boolean,
    val peakAmplitude: Float,
    val errorMessageVi: String? = null,
)

/**
 * Pure Kotlin PCM-to-WAV framing, RMS amplitude metering, and microphone fallback resolution.
 */
object WavPcmEncoder {
    const val SAMPLE_RATE_HZ = 16_000
    const val CHANNEL_COUNT = 1
    const val BITS_PER_SAMPLE = 16
    const val MAX_RECORDING_SECONDS = 15

    fun resolveAudioAvailability(
        hasPermission: Boolean,
        hasMicrophoneHardware: Boolean,
        initFailed: Boolean,
    ): AudioCaptureAvailability =
        when {
            !hasMicrophoneHardware || initFailed -> AudioCaptureAvailability.UNAVAILABLE
            !hasPermission -> AudioCaptureAvailability.PERMISSION_REQUIRED
            else -> AudioCaptureAvailability.READY
        }

    fun computeRawRms(
        samples: ShortArray,
        count: Int,
    ): Float {
        if (count <= 0 || samples.isEmpty()) return 0f
        val safeCount = count.coerceAtMost(samples.size)
        var sumSquares = 0.0
        for (i in 0 until safeCount) {
            val normalized = samples[i].toDouble() / Short.MAX_VALUE.toDouble()
            sumSquares += normalized * normalized
        }
        return sqrt(sumSquares / safeCount.toDouble()).toFloat()
    }

    private const val QUIET_RMS_FLOOR = 0.0005f
    private const val MIN_DBFS_FOR_METER = -60f

    fun computeNormalizedAmplitude(
        samples: ShortArray,
        count: Int,
    ): Float = computeNormalizedAmplitudeFromRms(computeRawRms(samples, count))

    /**
     * Maps normalized RMS (`[0..1]`) to perceptual logarithmic meter scale (`-60 dBFS .. 0 dBFS`)
     * so quiet mobile microphones still animate speech bars clearly while silence stays `0f`.
     */
    fun computeNormalizedAmplitudeFromRms(rawRms: Float): Float {
        if (!rawRms.isFinite() || rawRms <= QUIET_RMS_FLOOR) return 0f
        val db = (20.0 * log10(rawRms.toDouble())).toFloat()
        return ((db - MIN_DBFS_FOR_METER) / -MIN_DBFS_FOR_METER).coerceIn(0f, 1f)
    }

    fun buildWavHeader(
        pcmDataSizeBytes: Int,
        sampleRateHz: Int = SAMPLE_RATE_HZ,
        channelCount: Int = CHANNEL_COUNT,
        bitsPerSample: Int = BITS_PER_SAMPLE,
    ): ByteArray {
        val safePcmSize = pcmDataSizeBytes.coerceAtLeast(0)
        val byteRate = sampleRateHz * channelCount * (bitsPerSample / 8)
        val blockAlign = channelCount * (bitsPerSample / 8)
        val riffChunkSize = 36 + safePcmSize

        val header = ByteArray(44)
        writeAscii(header, 0, "RIFF")
        writeLeInt(header, 4, riffChunkSize)
        writeAscii(header, 8, "WAVE")
        writeAscii(header, 12, "fmt ")
        writeLeInt(header, 16, 16) // PCM subchunk size
        writeLeShort(header, 20, 1) // AudioFormat = 1 (PCM)
        writeLeShort(header, 22, channelCount)
        writeLeInt(header, 24, sampleRateHz)
        writeLeInt(header, 28, byteRate)
        writeLeShort(header, 32, blockAlign)
        writeLeShort(header, 34, bitsPerSample)
        writeAscii(header, 36, "data")
        writeLeInt(header, 40, safePcmSize)
        return header
    }

    private fun writeAscii(
        target: ByteArray,
        offset: Int,
        text: String,
    ) {
        for (i in text.indices) {
            target[offset + i] = text[i].code.toByte()
        }
    }

    private fun writeLeInt(
        target: ByteArray,
        offset: Int,
        value: Int,
    ) {
        target[offset] = (value and 0xFF).toByte()
        target[offset + 1] = ((value ushr 8) and 0xFF).toByte()
        target[offset + 2] = ((value ushr 16) and 0xFF).toByte()
        target[offset + 3] = ((value ushr 24) and 0xFF).toByte()
    }

    private fun writeLeShort(
        target: ByteArray,
        offset: Int,
        value: Int,
    ) {
        target[offset] = (value and 0xFF).toByte()
        target[offset + 1] = ((value ushr 8) and 0xFF).toByte()
    }
}

/**
 * Real Android `AudioRecord` PCM/WAV voice capture adapter into app cache dir with live
 * amplitude callbacks and crash-free fallback on emulators or denied microphone permissions.
 */
class AndroidAudioRecorder(
    private val context: Context,
) {
    private val recordingFlag = AtomicBoolean(false)
    private val lock = Any()

    private var audioRecord: AudioRecord? = null
    private var agcEffect: AutomaticGainControl? = null
    private var captureThread: Thread? = null
    private var pcmBuffer: ByteArrayOutputStream? = null
    private var startedAtMs: Long = 0L

    @Volatile
    private var peakAmplitude: Float = 0f

    @Volatile
    private var lastInitFailed: Boolean = false

    fun hasAudioPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    fun hasMicrophoneHardware(): Boolean =
        runCatching {
            context.packageManager.hasSystemFeature(PackageManager.FEATURE_MICROPHONE)
        }.getOrDefault(false)

    fun currentAvailability(): AudioCaptureAvailability =
        WavPcmEncoder.resolveAudioAvailability(
            hasPermission = hasAudioPermission(),
            hasMicrophoneHardware = hasMicrophoneHardware(),
            initFailed = lastInitFailed,
        )

    fun isRecording(): Boolean = recordingFlag.get()

    // Guarded by hasAudioPermission() check at line 179; Android Lint cannot trace permission helpers.
    @SuppressLint("MissingPermission")
    fun startRecording(
        onPcmChunk: ((rawRms: Float, chunkDurationMs: Long) -> Unit)? = null,
        onAmplitudeLevel: (Float) -> Unit = {},
    ): Boolean {
        if (!hasAudioPermission() || !hasMicrophoneHardware()) {
            return false
        }
        synchronized(lock) {
            if (recordingFlag.get()) {
                return true
            }
            val minBuffer =
                runCatching {
                    AudioRecord.getMinBufferSize(
                        WavPcmEncoder.SAMPLE_RATE_HZ,
                        AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT,
                    )
                }.getOrDefault(AudioRecord.ERROR_BAD_VALUE)

            if (minBuffer <= 0) {
                lastInitFailed = true
                return false
            }

            val bufferBytes = (minBuffer * 2).coerceAtLeast(4096)
            val recorder =
                createAudioRecordSafe(MediaRecorder.AudioSource.MIC, bufferBytes)
                    ?: createAudioRecordSafe(MediaRecorder.AudioSource.VOICE_RECOGNITION, bufferBytes)

            if (recorder == null) {
                lastInitFailed = true
                return false
            }

            agcEffect =
                runCatching {
                    if (AutomaticGainControl.isAvailable()) {
                        AutomaticGainControl.create(recorder.audioSessionId)?.apply {
                            enabled = true
                        }
                    } else {
                        null
                    }
                }.getOrNull()

            val started =
                runCatching {
                    recorder.startRecording()
                    recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING
                }.getOrDefault(false)

            if (!started) {
                runCatching { agcEffect?.release() }
                agcEffect = null
                runCatching { recorder.release() }
                lastInitFailed = true
                return false
            }

            lastInitFailed = false
            peakAmplitude = 0f
            startedAtMs = System.currentTimeMillis()
            val outStream = ByteArrayOutputStream(WavPcmEncoder.SAMPLE_RATE_HZ * 4)
            audioRecord = recorder
            pcmBuffer = outStream
            recordingFlag.set(true)

            val maxPcmBytes =
                WavPcmEncoder.SAMPLE_RATE_HZ *
                    WavPcmEncoder.CHANNEL_COUNT *
                    (WavPcmEncoder.BITS_PER_SAMPLE / 8) *
                    WavPcmEncoder.MAX_RECORDING_SECONDS

            captureThread =
                thread(start = true, isDaemon = true, name = "wordway-audio-capture") {
                    val readShorts = ShortArray(1024)
                    val byteChunk = ByteArray(readShorts.size * 2)
                    while (recordingFlag.get()) {
                        val readCount =
                            runCatching { recorder.read(readShorts, 0, readShorts.size) }.getOrDefault(-1)
                        if (readCount <= 0) {
                            if (readCount < 0) break
                            continue
                        }
                        val rawRms = WavPcmEncoder.computeRawRms(readShorts, readCount)
                        val level = WavPcmEncoder.computeNormalizedAmplitudeFromRms(rawRms)
                        if (level > peakAmplitude) {
                            peakAmplitude = level
                        }
                        runCatching { onAmplitudeLevel(level) }
                        if (onPcmChunk != null) {
                            val chunkDurationMs =
                                (readCount.toLong() * 1_000L / WavPcmEncoder.SAMPLE_RATE_HZ.toLong()).coerceAtLeast(1L)
                            runCatching { onPcmChunk(rawRms, chunkDurationMs) }
                        }

                        val chunkBytes = readCount * 2
                        for (i in 0 until readCount) {
                            val sample = readShorts[i].toInt()
                            byteChunk[i * 2] = (sample and 0xFF).toByte()
                            byteChunk[i * 2 + 1] = ((sample ushr 8) and 0xFF).toByte()
                        }
                        synchronized(outStream) {
                            if (outStream.size() + chunkBytes <= maxPcmBytes) {
                                outStream.write(byteChunk, 0, chunkBytes)
                            } else {
                                recordingFlag.set(false)
                            }
                        }
                    }
                    runCatching { onAmplitudeLevel(0f) }
                }

            return true
        }
    }

    fun stopRecording(): AudioRecordingResult {
        val wasRecording = recordingFlag.getAndSet(false)
        val recorder: AudioRecord?
        val agc: AutomaticGainControl?
        val worker: Thread?
        val buffer: ByteArrayOutputStream?
        val elapsedMs: Long
        val peak: Float

        synchronized(lock) {
            recorder = audioRecord
            agc = agcEffect
            worker = captureThread
            buffer = pcmBuffer
            audioRecord = null
            agcEffect = null
            captureThread = null
            pcmBuffer = null
            elapsedMs = if (startedAtMs > 0L) (System.currentTimeMillis() - startedAtMs).coerceAtLeast(0L) else 0L
            peak = peakAmplitude
            startedAtMs = 0L
        }

        runCatching { recorder?.stop() }
        runCatching { worker?.join(350) }
        runCatching { agc?.release() }
        runCatching { recorder?.release() }

        if (!wasRecording || buffer == null) {
            return AudioRecordingResult(
                audioUri = null,
                durationMs = elapsedMs,
                usedLiveMic = false,
                peakAmplitude = 0f,
            )
        }

        val pcmBytes = synchronized(buffer) { buffer.toByteArray() }
        if (pcmBytes.isEmpty()) {
            return AudioRecordingResult(
                audioUri = null,
                durationMs = elapsedMs,
                usedLiveMic = false,
                peakAmplitude = peak,
                errorMessageVi = "Không thu được âm thanh từ micro.",
            )
        }

        return runCatching {
            val dir = File(context.cacheDir, AUDIO_CACHE_DIR_NAME).apply { mkdirs() }
            val wavFile = File(dir, "$AUDIO_FILE_PREFIX${UUID.randomUUID()}.wav")
            val header = WavPcmEncoder.buildWavHeader(pcmDataSizeBytes = pcmBytes.size)
            FileOutputStream(wavFile).use { out ->
                out.write(header)
                out.write(pcmBytes)
            }
            val wavCanonical = runCatching { wavFile.canonicalPath }.getOrDefault(wavFile.absolutePath)
            TempMediaCachePruner.pruneDirectory(
                directory = dir,
                maxFiles = MAX_AUDIO_CACHE_FILES,
                maxAgeMs = AUDIO_CACHE_TTL_MS,
                prefixFilter = AUDIO_FILE_PREFIX,
                protectedPaths = setOf(wavCanonical),
            )
            AudioRecordingResult(
                audioUri = wavFile.toURI().toString(),
                durationMs = elapsedMs,
                usedLiveMic = true,
                peakAmplitude = peak,
            )
        }.getOrElse {
            AudioRecordingResult(
                audioUri = null,
                durationMs = elapsedMs,
                usedLiveMic = false,
                peakAmplitude = peak,
                errorMessageVi = "Không thể lưu tệp ghi âm tạm.",
            )
        }
    }

    fun cancelAndRelease() {
        if (recordingFlag.get()) {
            stopRecording()
        } else {
            val agcToRelease: AutomaticGainControl?
            val recorderToRelease: AudioRecord?
            synchronized(lock) {
                agcToRelease = agcEffect
                recorderToRelease = audioRecord
                agcEffect = null
                audioRecord = null
                captureThread = null
                pcmBuffer = null
            }
            runCatching { agcToRelease?.release() }
            runCatching { recorderToRelease?.release() }
        }
    }

    fun pruneStaleCaptures() {
        TempMediaCachePruner.pruneDirectory(
            directory = File(context.cacheDir, AUDIO_CACHE_DIR_NAME),
            maxFiles = MAX_AUDIO_CACHE_FILES,
            maxAgeMs = AUDIO_CACHE_TTL_MS,
            prefixFilter = AUDIO_FILE_PREFIX,
        )
    }

    // Only invoked by startRecording() immediately after hasAudioPermission() verifies RECORD_AUDIO.
    @SuppressLint("MissingPermission")
    private fun createAudioRecordSafe(
        audioSource: Int,
        bufferBytes: Int,
    ): AudioRecord? =
        runCatching {
            val candidate =
                AudioRecord(
                    audioSource,
                    WavPcmEncoder.SAMPLE_RATE_HZ,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufferBytes,
                )
            if (candidate.state == AudioRecord.STATE_INITIALIZED) {
                candidate
            } else {
                candidate.release()
                null
            }
        }.getOrNull()

    companion object {
        private const val AUDIO_CACHE_DIR_NAME = "audio_captures"
        private const val AUDIO_FILE_PREFIX = "voice-"
        private const val MAX_AUDIO_CACHE_FILES = 16
        private const val AUDIO_CACHE_TTL_MS = 6L * 60L * 60L * 1000L
    }
}

/**
 * Real-time adaptive RMS Voice Activity Detector (RMS-VAD) for automatic speech endpointing
 * (`ADR-0013`). Tracks the live ambient noise floor via exponential moving average so both quiet
 * handheld microphones (`~0.0012` RMS speech) and normal mics detect speech onset accurately,
 * signaling endpointing after [trailingSilenceMs] (`1,100 ms`) of post-speech quiet or
 * [maxNoSpeechDurationMs] (`5,500 ms`) if no speech occurs.
 */
class RmsVadEndpointDetector(
    private val speechStartRmsThreshold: Float = DEFAULT_SPEECH_START_RMS,
    private val silenceRmsThreshold: Float = DEFAULT_SILENCE_RMS,
    private val minSpeechDurationMs: Long = DEFAULT_MIN_SPEECH_DURATION_MS,
    private val trailingSilenceMs: Long = DEFAULT_TRAILING_SILENCE_MS,
    private val maxNoSpeechDurationMs: Long = DEFAULT_NO_SPEECH_TIMEOUT_MS,
) {
    private var speechDetected: Boolean = false
    private var speechDurationMs: Long = 0L
    private var quietDurationMs: Long = 0L
    private var elapsedMs: Long = 0L
    private var noiseFloorRms: Float? = null
    private var endpointTriggered: Boolean = false

    val hasDetectedSpeech: Boolean
        get() = speechDetected

    val isEndpointTriggered: Boolean
        get() = endpointTriggered

    fun onFrame(
        rawRms: Float,
        frameDurationMs: Long,
    ): Boolean {
        if (endpointTriggered) return true
        if (frameDurationMs <= 0L) return false

        val safeRms = if (rawRms.isFinite() && rawRms > 0f) rawRms else 0f
        elapsedMs += frameDurationMs

        if (noiseFloorRms == null) {
            if (safeRms <= 0f) {
                if (maxNoSpeechDurationMs > 0L && elapsedMs >= maxNoSpeechDurationMs) {
                    endpointTriggered = true
                    return true
                }
                return false
            }
            noiseFloorRms = safeRms
            if (safeRms >= speechStartRmsThreshold) {
                speechDetected = true
                speechDurationMs += frameDurationMs
                quietDurationMs = 0L
            }
            return false
        }

        val floor = noiseFloorRms!!
        val effectiveStartThreshold =
            max(
                MIN_ADAPTIVE_SPEECH_RMS,
                min(speechStartRmsThreshold, floor * SPEECH_START_NOISE_MULTIPLIER),
            )
        val effectiveSilenceThreshold =
            max(
                MIN_ADAPTIVE_SILENCE_RMS,
                min(silenceRmsThreshold, floor * SILENCE_NOISE_MULTIPLIER),
            )

        if (!speechDetected) {
            if (safeRms >= effectiveStartThreshold) {
                speechDetected = true
                speechDurationMs += frameDurationMs
                quietDurationMs = 0L
                return false
            }
            noiseFloorRms = floor * NOISE_EMA_KEEP + safeRms * NOISE_EMA_UPDATE
            if (maxNoSpeechDurationMs > 0L && elapsedMs >= maxNoSpeechDurationMs) {
                endpointTriggered = true
                return true
            }
            return false
        }

        if (safeRms >= effectiveSilenceThreshold) {
            speechDurationMs += frameDurationMs
            quietDurationMs = 0L
            return false
        }

        quietDurationMs += frameDurationMs
        if (speechDurationMs >= minSpeechDurationMs && quietDurationMs >= trailingSilenceMs) {
            endpointTriggered = true
            return true
        }
        return false
    }

    fun reset() {
        speechDetected = false
        speechDurationMs = 0L
        quietDurationMs = 0L
        elapsedMs = 0L
        noiseFloorRms = null
        endpointTriggered = false
    }

    companion object {
        const val DEFAULT_SPEECH_START_RMS = 0.015f
        const val DEFAULT_SILENCE_RMS = 0.008f
        const val DEFAULT_MIN_SPEECH_DURATION_MS = 400L
        const val DEFAULT_TRAILING_SILENCE_MS = 1_100L
        const val DEFAULT_NO_SPEECH_TIMEOUT_MS = 5_500L
        private const val MIN_ADAPTIVE_SPEECH_RMS = 0.0012f
        private const val MIN_ADAPTIVE_SILENCE_RMS = 0.00085f
        private const val SPEECH_START_NOISE_MULTIPLIER = 2.6f
        private const val SILENCE_NOISE_MULTIPLIER = 1.8f
        private const val NOISE_EMA_KEEP = 0.92f
        private const val NOISE_EMA_UPDATE = 0.08f
    }
}
