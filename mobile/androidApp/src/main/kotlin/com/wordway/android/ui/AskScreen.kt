package com.wordway.android.ui

import android.Manifest
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wordway.android.platform.AndroidAudioRecorder
import com.wordway.android.platform.AndroidBitmapLoader
import com.wordway.android.platform.AndroidCameraController
import com.wordway.android.platform.AndroidMagicTouchStickerProcessor
import com.wordway.android.platform.AndroidModelReadinessPolicy
import com.wordway.android.platform.AndroidPhotoCompressor
import com.wordway.android.platform.AndroidSpeechRecognizerAdapter
import com.wordway.android.platform.CameraAvailabilityState
import com.wordway.android.platform.NormalizedCropRect
import com.wordway.android.platform.OfflineAiWarmupState
import com.wordway.android.platform.RmsVadEndpointDetector
import com.wordway.android.platform.SpeechDictationPolicy
import com.wordway.android.platform.WordwayAndroidHaptics
import com.wordway.android.platform.WordwayLiveCameraPreview
import com.wordway.shared.contracts.CardCandidate
import com.wordway.shared.contracts.Response
import com.wordway.shared.contracts.ResponseSegment
import com.wordway.shared.core.LanguageCode
import com.wordway.shared.core.LearnerMutationOutcome
import com.wordway.shared.core.LearnerSlice
import com.wordway.shared.core.Level
import com.wordway.shared.core.Persona
import com.wordway.shared.core.ProcessingMode
import com.wordway.shared.core.TargetLanguage
import com.wordway.shared.core.TrackMutationOutcome
import com.wordway.shared.core.WordwayCore
import com.wordway.shared.core.WordwayDisplayLabels
import com.wordway.shared.core.WordwayUiTextFormatters
import com.wordway.shared.core.ask.AskInputStyle
import com.wordway.shared.core.ask.AskPhase
import com.wordway.shared.core.ask.ThinkingStage
import com.wordway.shared.core.packs.ModelPackItemUi
import com.wordway.shared.core.packs.ModelPackRole
import com.wordway.shared.core.packs.ModelPacksUiState
import com.wordway.shared.core.packs.OfflineSetupBannerState
import com.wordway.shared.core.packs.PackDownloadOutcome
import com.wordway.shared.core.packs.PackStage
import com.wordway.shared.core.packs.downloadPercent
import com.wordway.shared.core.packs.downloadProgressFraction
import com.wordway.shared.core.speech.SoundCue
import com.wordway.shared.core.speech.TtsPlaybackState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 3-Style Camera Ask Screen (ADR-0010):
 * Explicit `Chụp` · `Nói` · `Nhập` ([AskInputStyle]) selector over KMP [com.wordway.shared.core.ask.AskSession].
 */
@Composable
fun AskScreen(
    core: WordwayCore,
    cameraController: AndroidCameraController,
    audioRecorder: AndroidAudioRecorder,
    speechRecognizer: AndroidSpeechRecognizerAdapter,
    photoCompressor: AndroidPhotoCompressor,
    stickerProcessor: AndroidMagicTouchStickerProcessor,
    isCloudConfigured: Boolean = false,
    selectedPhotoUri: String?,
    onSelectPhotoUri: (String?) -> Unit,
    onPickGalleryPhoto: () -> Unit,
    onOpenSettings: () -> Unit = {},
    onShowError: (String) -> Unit = {},
    onHideBottomBarChanged: (Boolean) -> Unit = {},
    offlineAiWarmupState: OfflineAiWarmupState = OfflineAiWarmupState.IDLE,
    lowOverheadThinkingUi: Boolean = false,
    onPrewarmTtsTerm: suspend (text: String, language: LanguageCode) -> Unit = { _, _ -> },
) {
    val scope = rememberCoroutineScope()
    val view = LocalView.current
    val askSession = core.ask
    val learnerState by core.learner.state.collectAsState()
    val askState by askSession.state.collectAsState()
    val modelPacksState by core.modelPacks.state.collectAsState()
    val hapticsEnabled = learnerState.learner.hapticsEnabled

    var cameraAvailability by remember { mutableStateOf(cameraController.currentAvailability()) }
    var useLiveViewfinder by remember { mutableStateOf(true) }
    var isCapturingPhoto by remember { mutableStateOf(false) }
    var flashActive by remember { mutableStateOf(false) }
    var instantSnapshotBitmap by remember { mutableStateOf<ImageBitmap?>(null) }

    var activeCropRect by remember { mutableStateOf(NormalizedCropRect.DEFAULT_CENTER_OBJECT) }
    var showCropSheet by remember { mutableStateOf(false) }

    // Voice capture & multimodal audio fallback state
    var isAsrListening by remember { mutableStateOf(false) }
    var liveAsrPartial by remember { mutableStateOf("") }
    val liveAsrRmsFlow = remember { MutableStateFlow(0f) }
    val liveAsrRms by liveAsrRmsFlow.collectAsState()
    var voiceJob by remember { mutableStateOf<Job?>(null) }
    var isRecordingAudioFallback by remember { mutableStateOf(false) }
    val fallbackMicAmplitudeFlow = remember { MutableStateFlow(0f) }
    val fallbackMicAmplitude by fallbackMicAmplitudeFlow.collectAsState()
    var fallbackRecordingJob by remember { mutableStateOf<Job?>(null) }
    var pendingVoiceAfterPermission by remember { mutableStateOf(false) }

    // Compact inline text composer
    var inlineQuestionText by remember { mutableStateOf("") }

    // Sheets
    var showCameraOptionsSheet by remember { mutableStateOf(false) }
    var lastCelebratedSaveNonce by remember { mutableIntStateOf(askState.saveBurstNonce) }

    val showResultOverlay = askState.showResultOverlay
    val overlayPresentation = AskInputFlowPolicy.classifyOverlay(askState)
    val isStreaming = askState.isStreaming
    val inputStyle = askState.inputStyle
    val hasCameraPermission =
        cameraAvailability != CameraAvailabilityState.PERMISSION_REQUIRED &&
            cameraAvailability != CameraAvailabilityState.PERMISSION_DENIED
    val density = LocalDensity.current
    val isImeVisible = WindowInsets.ime.getBottom(density) > 0

    suspend fun captureLiveCameraFrame(): CapturedCameraPhoto? {
        if (cameraAvailability != CameraAvailabilityState.LIVE_READY || !useLiveViewfinder) return null
        if (instantSnapshotBitmap == null) {
            withContext(Dispatchers.Main.immediate) {
                instantSnapshotBitmap = cameraController.capturePreviewSnapshotBitmap()
            }
        }
        isCapturingPhoto = true
        flashActive = true
        val capture =
            try {
                cameraController.capturePhoto(batterySaver = learnerState.learner.batterySaver)
            } finally {
                isCapturingPhoto = false
            }
        val rawUri =
            capture.photoUri ?: run {
                instantSnapshotBitmap = null
                return null
            }
        activeCropRect = NormalizedCropRect.DEFAULT_CENTER_OBJECT
        val cropped =
            withContext(Dispatchers.IO) {
                photoCompressor.cropSquareObjectPhoto(
                    sourceUriString = rawUri,
                    rect = NormalizedCropRect.DEFAULT_CENTER_OBJECT,
                    batterySaver = learnerState.learner.batterySaver,
                )
            }
        return CapturedCameraPhoto(
            rawPhotoUri = rawUri,
            croppedPhotoUri = cropped ?: rawUri,
        )
    }

    suspend fun prepareGalleryPhoto(uri: String): CapturedCameraPhoto {
        val cropped =
            withContext(Dispatchers.IO) {
                photoCompressor.cropSquareObjectPhoto(
                    sourceUriString = uri,
                    rect = NormalizedCropRect.DEFAULT_CENTER_OBJECT,
                    batterySaver = learnerState.learner.batterySaver,
                )
            }
        activeCropRect = NormalizedCropRect.DEFAULT_CENTER_OBJECT
        return CapturedCameraPhoto(
            rawPhotoUri = uri,
            croppedPhotoUri = cropped ?: uri,
        )
    }

    val flowCoordinator =
        remember(askSession, core.speechRecognizer, cameraController, photoCompressor) {
            AskInputFlowCoordinator(
                askSession = askSession,
                speechRecognizer = core.speechRecognizer,
                captureLiveFrame = { captureLiveCameraFrame() },
                prepareGalleryPhoto = { uri -> prepareGalleryPhoto(uri) },
                isLiveViewfinderReady = {
                    cameraAvailability == CameraAvailabilityState.LIVE_READY && useLiveViewfinder
                },
            )
        }

    val cameraPermissionLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            cameraAvailability =
                cameraController.currentAvailability(
                    permissionPreviouslyRequested = true,
                    bindFailed = false,
                )
            if (granted) {
                useLiveViewfinder = true
                WordwayAndroidHaptics.performSuccess(view, hapticsEnabled)
            }
        }

    val audioPermissionLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            speechRecognizer.refreshAvailability()
            if (granted) {
                pendingVoiceAfterPermission = true
            } else {
                pendingVoiceAfterPermission = false
            }
        }

    DisposableEffect(audioRecorder, core.speechRecognizer) {
        onDispose {
            voiceJob?.cancel()
            voiceJob = null
            fallbackRecordingJob?.cancel()
            fallbackRecordingJob = null
            core.speechRecognizer.cancel()
            core.setMicrophoneDucking(false)
            audioRecorder.cancelAndRelease()
        }
    }

    val hideBottomBar =
        AskInputFlowPolicy.shouldHideBottomNavBar(
            showResultOverlay = showResultOverlay,
            showCropSheet = showCropSheet,
            showPersonaSheet = showCameraOptionsSheet,
            isImeVisible = isImeVisible,
        )

    LaunchedEffect(hideBottomBar) {
        onHideBottomBarChanged(hideBottomBar)
    }

    DisposableEffect(Unit) {
        onDispose {
            onHideBottomBarChanged(false)
        }
    }

    LaunchedEffect(askState.saveBurstNonce) {
        if (askState.saveBurstNonce > lastCelebratedSaveNonce && askState.saveBurstNonce > 0) {
            lastCelebratedSaveNonce = askState.saveBurstNonce
            core.playSoundEffect(SoundCue.CARD_SAVED)
            WordwayAndroidHaptics.performSuccess(view, hapticsEnabled)
        }
    }

    LaunchedEffect(flashActive) {
        if (flashActive) {
            delay(160)
            flashActive = false
        }
    }

    val targetLanguage = learnerState.activeTrack?.targetLanguage ?: TargetLanguage.EN
    val targetLanguageName = WordwayDisplayLabels.targetLanguageNameVi(targetLanguage)
    val allRequiredModelsReady =
        AndroidModelReadinessPolicy.isAllRequiredModelsReady(
            processingMode = learnerState.processingMode,
            modelPacksState = modelPacksState,
        )

    fun ensureAllModelsReadyOrShowNotice(): Boolean {
        if (allRequiredModelsReady) return true
        val blockedMsg =
            AndroidModelReadinessPolicy.askBlockedMessageVi(
                processingMode = learnerState.processingMode,
                modelPacksState = modelPacksState,
            )
        if (blockedMsg.isNotBlank()) {
            onShowError(blockedMsg)
        }
        return false
    }

    // Gallery pick handling: instant inference in PHOTO style, anchored photo in VOICE/TEXT styles
    LaunchedEffect(selectedPhotoUri) {
        val uri = selectedPhotoUri?.trim()
        if (!uri.isNullOrEmpty() && !uri.startsWith("demo://", ignoreCase = true)) {
            if (inputStyle == AskInputStyle.PHOTO && !allRequiredModelsReady) {
                ensureAllModelsReadyOrShowNotice()
                onSelectPhotoUri(null)
            } else {
                instantSnapshotBitmap = null
                useLiveViewfinder = false
                flowCoordinator.handleGalleryPhotoSelected(uri)
                onSelectPhotoUri(null)
            }
        }
    }

    val activeDisplayPhotoUri = askState.activeDisplayPhotoUri
    val activeCardPhotoUri = askState.activeCardPhotoUri
    val hasAnchoredPhoto = flowCoordinator.hasAnchoredPhoto(askState)
    val isActiveCardSticker = askState.isActiveCardSticker
    val frozenFrameBitmap by rememberDecodedPhotoBitmap(askState.rawPhotoUri ?: activeDisplayPhotoUri)
    val circularObjectBitmap by rememberDecodedPhotoBitmap(activeCardPhotoUri)

    val isListening = isAsrListening || isRecordingAudioFallback
    val liveWaveformLevel = if (isAsrListening) liveAsrRms else fallbackMicAmplitude

    LaunchedEffect(askState.phase, hasAnchoredPhoto, isCapturingPhoto, isListening) {
        if (askState.phase == AskPhase.Viewfinder && !hasAnchoredPhoto && !isCapturingPhoto && !isListening) {
            instantSnapshotBitmap = null
        }
    }

    LaunchedEffect(askState.queuedAsks) {
        if (askState.queuedAsks.isNotEmpty()) {
            askState.queuedAsks.forEach { queued ->
                askSession.deleteQueuedAsk(queued.id)
            }
        }
    }

    val primaryCandidateTerm =
        askState.candidates
            .firstOrNull()
            ?.term
            ?.trim()
    val primaryCandidateExample =
        askState.candidates
            .firstOrNull()
            ?.example
            ?.target
            ?.trim()
    val ttsBusy = askState.ttsState.isSpeaking || askState.ttsState.isSynthesizing
    LaunchedEffect(askState.phase, primaryCandidateTerm, primaryCandidateExample, targetLanguage, ttsBusy) {
        if (askState.phase is AskPhase.Answered && !ttsBusy) {
            if (!primaryCandidateTerm.isNullOrEmpty()) {
                onPrewarmTtsTerm(primaryCandidateTerm, targetLanguage.languageCode)
            }
            if (!primaryCandidateExample.isNullOrEmpty()) {
                onPrewarmTtsTerm(primaryCandidateExample, targetLanguage.languageCode)
            }
        }
    }

    fun captureLiveSnapshot() {
        if (instantSnapshotBitmap == null &&
            !hasAnchoredPhoto &&
            cameraAvailability == CameraAvailabilityState.LIVE_READY &&
            useLiveViewfinder
        ) {
            instantSnapshotBitmap = cameraController.capturePreviewSnapshotBitmap()
        }
    }

    fun startMultimodalAudioFallback(isFollowUp: Boolean) {
        fallbackRecordingJob?.cancel()
        isRecordingAudioFallback = true
        fallbackMicAmplitudeFlow.value = 0f
        fallbackRecordingJob =
            scope.launch {
                core.setMicrophoneDucking(true)
                val endpointSignal = CompletableDeferred<Unit>()
                val vad = RmsVadEndpointDetector()
                val endpointFired = AtomicBoolean(false)
                try {
                    val started =
                        audioRecorder.startRecording(
                            onPcmChunk = { rawRms, chunkDurationMs ->
                                if (vad.onFrame(rawRms = rawRms, frameDurationMs = chunkDurationMs) &&
                                    endpointFired.compareAndSet(false, true)
                                ) {
                                    endpointSignal.complete(Unit)
                                }
                            },
                            onAmplitudeLevel = { level ->
                                fallbackMicAmplitudeFlow.value = level
                            },
                        )
                    if (!started) {
                        isRecordingAudioFallback = false
                        if (isFollowUp) {
                            askSession.askFollowUp()
                        } else {
                            askSession.askPhoto()
                        }
                        return@launch
                    }
                    withTimeoutOrNull(8_000L) {
                        endpointSignal.await()
                    }
                    if (isRecordingAudioFallback) {
                        isRecordingAudioFallback = false
                        fallbackMicAmplitudeFlow.value = 0f
                        val rec = withContext(Dispatchers.IO) { audioRecorder.stopRecording() }
                        if (isFollowUp) {
                            askSession.askFollowUp(questionText = null, audioUri = rec.audioUri)
                        } else {
                            askSession.askPhoto(questionText = null, audioUri = rec.audioUri)
                        }
                    }
                } finally {
                    isRecordingAudioFallback = false
                    fallbackMicAmplitudeFlow.value = 0f
                    core.setMicrophoneDucking(false)
                }
            }
    }

    fun cancelActiveVoiceCapture() {
        voiceJob?.cancel()
        voiceJob = null
        fallbackRecordingJob?.cancel()
        fallbackRecordingJob = null
        core.speechRecognizer.cancel()
        core.setMicrophoneDucking(false)
        audioRecorder.cancelAndRelease()
        if (flowCoordinator.clearEphemeralLiveAnchor()) {
            instantSnapshotBitmap = null
        }
        isAsrListening = false
        liveAsrPartial = ""
        liveAsrRmsFlow.value = 0f
        isRecordingAudioFallback = false
        fallbackMicAmplitudeFlow.value = 0f
    }

    fun triggerVoiceCapture(isFollowUp: Boolean) {
        if (isStreaming || isCapturingPhoto) return
        if (!ensureAllModelsReadyOrShowNotice()) return
        WordwayAndroidHaptics.performTap(view, hapticsEnabled)

        if (isRecordingAudioFallback) {
            fallbackRecordingJob?.cancel()
            fallbackRecordingJob = null
            isRecordingAudioFallback = false
            fallbackMicAmplitudeFlow.value = 0f
            scope.launch {
                val rec = withContext(Dispatchers.IO) { audioRecorder.stopRecording() }
                core.setMicrophoneDucking(false)
                if (isFollowUp) {
                    askSession.askFollowUp(questionText = null, audioUri = rec.audioUri)
                } else {
                    askSession.askPhoto(questionText = null, audioUri = rec.audioUri)
                }
            }
            return
        }

        if (isAsrListening) {
            core.speechRecognizer.stopListening()
            return
        }

        if (!speechRecognizer.hasRecordAudioPermission()) {
            pendingVoiceAfterPermission = false
            audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            return
        }

        if (!isFollowUp) {
            captureLiveSnapshot()
        }
        voiceJob?.cancel()
        voiceJob =
            scope.launch {
                core.setMicrophoneDucking(true)
                isAsrListening = true
                liveAsrPartial = ""
                liveAsrRmsFlow.value = 0f
                try {
                    flowCoordinator.triggerVoiceCapture(
                        isFollowUp = isFollowUp,
                        languageTag = SpeechDictationPolicy.DEFAULT_LOCALE_TAG,
                        onPartial = { partial -> liveAsrPartial = partial },
                        onRmsChanged = { rms -> liveAsrRmsFlow.value = rms },
                        onFallbackToRawAudio = { followUp ->
                            isAsrListening = false
                            liveAsrPartial = ""
                            liveAsrRmsFlow.value = 0f
                            startMultimodalAudioFallback(isFollowUp = followUp)
                        },
                    )
                } finally {
                    isAsrListening = false
                    liveAsrRmsFlow.value = 0f
                    if (!isRecordingAudioFallback) {
                        core.setMicrophoneDucking(false)
                    }
                }
            }
    }

    LaunchedEffect(pendingVoiceAfterPermission) {
        if (pendingVoiceAfterPermission) {
            pendingVoiceAfterPermission = false
            if (inputStyle == AskInputStyle.VOICE && !isListening) {
                triggerVoiceCapture(isFollowUp = false)
            }
        }
    }

    fun triggerPhotoShutter() {
        if (isStreaming || isCapturingPhoto) return
        if (!ensureAllModelsReadyOrShowNotice()) return
        core.playSoundEffect(SoundCue.TAP)
        WordwayAndroidHaptics.performTap(view, hapticsEnabled)
        captureLiveSnapshot()
        scope.launch {
            flowCoordinator.triggerPhotoShutter()
        }
    }

    fun returnToLiveCamera() {
        cancelActiveVoiceCapture()
        val shouldCleanTempMedia = askState.savedCardIdsByTerm.isEmpty()
        val staleRaw = askState.rawPhotoUri
        val staleCropped = askState.croppedPhotoUri
        val staleSticker = askState.stickerPhotoUri
        instantSnapshotBitmap = null
        flowCoordinator.returnToLiveCamera()
        onSelectPhotoUri(null)
        useLiveViewfinder = true
        if (shouldCleanTempMedia) {
            scope.launch(Dispatchers.IO) {
                photoCompressor.deleteUnreferencedPhoto(staleRaw)
                photoCompressor.deleteUnreferencedPhoto(staleCropped)
                stickerProcessor.deleteUnreferencedSticker(staleSticker)
            }
        }
    }

    BackHandler(
        enabled =
            AskInputFlowPolicy.shouldInterceptBack(
                presentation = overlayPresentation,
                isListening = isListening,
            ),
    ) {
        when (overlayPresentation) {
            AskOverlayPresentation.THINKING_SPHERE -> {
                cancelActiveVoiceCapture()
                flowCoordinator.cancelThinking(onReturnToLiveCamera = { returnToLiveCamera() })
            }
            AskOverlayPresentation.SINGLE_VOCAB_RESULT,
            AskOverlayPresentation.NOTICE_ONLY,
            -> returnToLiveCamera()
            AskOverlayPresentation.NONE -> cancelActiveVoiceCapture()
        }
    }

    Box(modifier = Modifier.fillMaxSize().background(WordwayColors.CameraDark)) {
        // 1. Keep CameraX PreviewView (TextureView) mounted underneath overlays to prevent
        // 300-800ms cold-reopen black screens on "Hỏi ảnh mới" / "Hủy", and render the Frame-0
        // snapshot or decoded photo over a solid dark backdrop without ever flashing the gallery fallback.
        val canShowLiveCamera = cameraAvailability == CameraAvailabilityState.LIVE_READY
        val pauseLivePreview =
            AskInputFlowPolicy.shouldPauseLiveCameraPreview(
                presentation = overlayPresentation,
                isCapturingPhoto = isCapturingPhoto,
            )
        val frozenBitmap = frozenFrameBitmap ?: instantSnapshotBitmap
        val hasAnyPhoto = hasAnchoredPhoto || askState.rawPhotoUri != null || askState.croppedPhotoUri != null
        val showFrozenStage =
            showResultOverlay ||
                instantSnapshotBitmap != null ||
                (!useLiveViewfinder && (frozenBitmap != null || hasAnyPhoto))

        if (canShowLiveCamera) {
            WordwayLiveCameraPreview(
                controller = cameraController,
                onAvailabilityChanged = { next -> cameraAvailability = next },
                isPaused = pauseLivePreview,
                modifier = Modifier.fillMaxSize(),
            )
        }
        if (showFrozenStage) {
            Box(modifier = Modifier.fillMaxSize().background(WordwayColors.CameraDark)) {
                if (frozenBitmap != null) {
                    Image(
                        bitmap = frozenBitmap,
                        contentDescription = "Khung hình đang hỏi",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        } else if (!canShowLiveCamera && !hasAnyPhoto) {
            Box(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(Color(0xFF1F2721), Color(0xFF141916)),
                            ),
                        ),
            )
        }

        // Soft dark gradient scrims for crisp readability over live/frozen camera frames
        if (overlayPresentation != AskOverlayPresentation.THINKING_SPHERE) {
            Box(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .height(170.dp)
                        .align(Alignment.TopCenter)
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(Color.Black.copy(alpha = 0.72f), Color.Transparent),
                            ),
                        ),
            )
            Box(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .height(if (showResultOverlay) 220.dp else 320.dp)
                        .align(Alignment.BottomCenter)
                        .background(
                            Brush.verticalGradient(
                                colors =
                                    listOf(
                                        Color.Transparent,
                                        Color.Black.copy(alpha = if (showResultOverlay) 0.62f else 0.88f),
                                    ),
                            ),
                        ),
            )
        }

        // Subtle shutter flash
        AnimatedVisibility(
            visible = flashActive,
            enter = fadeIn(tween(40)),
            exit = fadeOut(tween(160)),
            modifier = Modifier.fillMaxSize(),
        ) {
            Box(modifier = Modifier.fillMaxSize().background(Color.White.copy(alpha = 0.75f)))
        }

        // 2. Active Stage: Structured Live Viewfinder Column OR Full-Screen / Bottom Ask Overlay
        val needsOfflineCoreSetup =
            learnerState.processingMode == ProcessingMode.OFFLINE && !askState.isOfflineCoreReady
        val showOfflineSetupCard =
            AskInputFlowPolicy.shouldShowOfflineSetupCard(
                hasCameraPermission = hasCameraPermission,
                needsOfflineCoreSetup = needsOfflineCoreSetup,
                showResultOverlay = showResultOverlay,
                inputStyle = inputStyle,
            )
        val needsMandatorySpeechSetup =
            !needsOfflineCoreSetup &&
                !allRequiredModelsReady
        val showMandatorySpeechCard =
            hasCameraPermission &&
                needsMandatorySpeechSetup &&
                !showResultOverlay &&
                inputStyle != AskInputStyle.TEXT

        AnimatedContent(
            targetState = overlayPresentation,
            transitionSpec = {
                val enter =
                    if (targetState == AskOverlayPresentation.SINGLE_VOCAB_RESULT) {
                        fadeIn(tween(220)) + slideInVertically(tween(240)) { it / 6 }
                    } else {
                        fadeIn(tween(200))
                    }
                enter togetherWith fadeOut(tween(160))
            },
            label = "askOverlayTransition",
            modifier = Modifier.fillMaxSize(),
        ) { activePresentation ->
            Box(modifier = Modifier.fillMaxSize()) {
                when (activePresentation) {
                    AskOverlayPresentation.THINKING_SPHERE ->
                        WordwayThinkingSphereOverlay(
                            stage = askState.thinkingStage ?: ThinkingStage.PREPARING_MEDIA,
                            hasPhoto = hasAnchoredPhoto,
                            detectedObject = askState.detectedObject,
                            lowOverheadMode =
                                learnerState.processingMode == ProcessingMode.OFFLINE &&
                                    (lowOverheadThinkingUi || learnerState.learner.batterySaver),
                            onCancel = {
                                cancelActiveVoiceCapture()
                                flowCoordinator.cancelThinking(onReturnToLiveCamera = { returnToLiveCamera() })
                            },
                            modifier = Modifier.fillMaxSize(),
                        )

                    AskOverlayPresentation.NOTICE_ONLY -> {
                        val phaseNotice =
                            when (val phase = askState.phase) {
                                is AskPhase.Queued ->
                                    "Không kết nối được AI đám mây. Kiểm tra mạng hoặc chuyển sang chế độ Ngoại tuyến."
                                is AskPhase.Failed -> phase.messageVi
                                else -> askState.statusNoticeVi.orEmpty()
                            }
                        val isErrorNotice = askState.phase is AskPhase.Failed || askState.phase is AskPhase.Queued
                        AskNoticeOnlyOverlay(
                            messageVi =
                                phaseNotice.ifBlank {
                                    "Không thể xử lý câu hỏi lúc này. Hãy thử chụp ảnh mới."
                                },
                            isError = isErrorNotice,
                            onAskNewPhoto = { returnToLiveCamera() },
                            modifier = Modifier.align(Alignment.BottomCenter),
                        )
                    }

                    AskOverlayPresentation.SINGLE_VOCAB_RESULT ->
                        SingleVocabAskResultOverlay(
                            targetLang = targetLanguage.languageCode,
                            targetLanguage = targetLanguage,
                            persona = learnerState.learner.persona,
                            processingMode = learnerState.processingMode,
                            segments = askState.segments,
                            completedResponse = askState.completedResponse,
                            candidates = askState.candidates,
                            savedCardIdsByTerm = askState.savedCardIdsByTerm,
                            cardPhotoBitmap = circularObjectBitmap,
                            isStickerCardVisual = isActiveCardSticker,
                            canEditCrop = askState.rawPhotoUri != null,
                            statusNotice = askState.statusNoticeVi,
                            runtimeFallbackNotice = askState.runtimeFallbackNoticeVi,
                            ttsState = askState.ttsState,
                            onEditCrop = { showCropSheet = true },
                            onOpenCameraOptions = { showCameraOptionsSheet = true },
                            onDismissRuntimeFallback = { askSession.dismissRuntimeFallbackNotice() },
                            onDismissTtsWarning = { askSession.clearTtsWarnings() },
                            onReplay = { askSession.replayResponse() },
                            onStopSpeech = { core.ttsOrchestrator?.stop() },
                            onSpeakWord = { text, lang -> askSession.speakText(text, lang) },
                            onSaveCandidate = { candidate ->
                                askSession.saveCandidate(candidate = candidate)
                            },
                            onAskNewPhoto = { returnToLiveCamera() },
                            modifier = Modifier.fillMaxSize(),
                        )

                    AskOverlayPresentation.NONE ->
                        Column(modifier = Modifier.fillMaxSize()) {
                            if (AskInputFlowPolicy.shouldShowTopBar(activePresentation)) {
                                PointAndSpeakTopBar(
                                    learnerState = learnerState,
                                    showReturnToCameraChip =
                                        (hasAnchoredPhoto || !useLiveViewfinder) && !showResultOverlay,
                                    canEditAnchoredCrop = askState.rawPhotoUri != null && !showResultOverlay,
                                    onOpenCameraOptions = { showCameraOptionsSheet = true },
                                    onReturnToLiveCamera = { returnToLiveCamera() },
                                    onEditAnchoredCrop = { showCropSheet = true },
                                )
                            }

                            // Open viewfinder viewport strictly between top bar and 3-style dock (>= 24.dp separation).
                            BoxWithConstraints(
                                modifier = Modifier.weight(1f).fillMaxWidth(),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (showOfflineSetupCard) {
                                    Column(
                                        modifier =
                                            Modifier
                                                .fillMaxSize()
                                                .verticalScroll(rememberScrollState())
                                                .padding(horizontal = 20.dp, vertical = 12.dp),
                                        verticalArrangement = Arrangement.Center,
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                    ) {
                                        FirstRunOfflineModelOnboardingCard(
                                            core = core,
                                            isCloudConfigured = isCloudConfigured,
                                            onOpenSettings = onOpenSettings,
                                            onShowError = onShowError,
                                        )
                                    }
                                } else if (showMandatorySpeechCard) {
                                    Column(
                                        modifier =
                                            Modifier
                                                .fillMaxSize()
                                                .verticalScroll(rememberScrollState())
                                                .padding(horizontal = 20.dp, vertical = 12.dp),
                                        verticalArrangement = Arrangement.Center,
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                    ) {
                                        MandatorySpeechPacksCameraCard(
                                            core = core,
                                            modelPacksState = modelPacksState,
                                            selectedLanguage = targetLanguage,
                                            onOpenSettings = onOpenSettings,
                                            onShowError = onShowError,
                                        )
                                    }
                                } else if (!hasCameraPermission && !hasAnyPhoto) {
                                    Column(
                                        modifier =
                                            Modifier
                                                .fillMaxSize()
                                                .verticalScroll(rememberScrollState())
                                                .padding(horizontal = 24.dp, vertical = 12.dp),
                                        verticalArrangement = Arrangement.Center,
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                    ) {
                                        CameraPermissionPromptCard(
                                            cameraAvailability = cameraAvailability,
                                            onRequestCameraPermission = {
                                                cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
                                            },
                                            onPickGalleryPhoto = { onPickGalleryPhoto() },
                                        )
                                    }
                                } else if (hasCameraPermission) {
                                    val isOfflineAiInitializing =
                                        learnerState.processingMode == ProcessingMode.OFFLINE &&
                                            askState.isOfflineCoreReady &&
                                            offlineAiWarmupState == OfflineAiWarmupState.INITIALIZING
                                    val guidanceText =
                                        when {
                                            isOfflineAiInitializing ->
                                                "Đang khởi động AI ngoại tuyến..."
                                            hasAnchoredPhoto && inputStyle == AskInputStyle.VOICE ->
                                                "Đã ghim ảnh, bấm nói để hỏi"
                                            inputStyle == AskInputStyle.PHOTO ->
                                                "Đưa vật vào khung rồi chụp"
                                            inputStyle == AskInputStyle.TEXT ->
                                                "Hướng camera rồi nhập câu hỏi"
                                            else ->
                                                "Hướng camera rồi bấm nói"
                                        }
                                    val reticleSize = minOf(196.dp, maxHeight - 112.dp)
                                    val showReticle = !hasAnchoredPhoto && reticleSize >= 120.dp
                                    val showGuidance = maxHeight >= 76.dp
                                    if (showGuidance) {
                                        Column(
                                            modifier =
                                                Modifier
                                                    .fillMaxWidth()
                                                    .padding(horizontal = 20.dp, vertical = 24.dp),
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                            verticalArrangement =
                                                Arrangement.spacedBy(14.dp, Alignment.CenterVertically),
                                        ) {
                                            Box(
                                                modifier =
                                                    Modifier
                                                        .clip(RoundedCornerShape(20.dp))
                                                        .background(WordwayColors.CameraGlass)
                                                        .border(
                                                            1.dp,
                                                            WordwayColors.CameraGlassStroke,
                                                            RoundedCornerShape(20.dp),
                                                        ).padding(horizontal = 16.dp, vertical = 8.dp),
                                            ) {
                                                if (isOfflineAiInitializing) {
                                                    val pulseTransition =
                                                        rememberInfiniteTransition(label = "offlineAiInitPulse")
                                                    val dotAlpha by pulseTransition.animateFloat(
                                                        initialValue = 0.35f,
                                                        targetValue = 0.35f,
                                                        animationSpec =
                                                            infiniteRepeatable(
                                                                animation =
                                                                    keyframes {
                                                                        durationMillis = 1400
                                                                        0.35f at 0 using FastOutSlowInEasing
                                                                        1f at 700 using FastOutSlowInEasing
                                                                        0.35f at 1400
                                                                    },
                                                            ),
                                                        label = "offlineAiDotAlpha",
                                                    )
                                                    Row(
                                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                                        verticalAlignment = Alignment.CenterVertically,
                                                    ) {
                                                        Box(
                                                            modifier =
                                                                Modifier
                                                                    .size(8.dp)
                                                                    .clip(CircleShape)
                                                                    .background(
                                                                        WordwayColors.BrandTangerine.copy(
                                                                            alpha = dotAlpha,
                                                                        ),
                                                                    ),
                                                        )
                                                        WordwayText(
                                                            text = guidanceText,
                                                            style = WordwayDesign.typography.labelChip,
                                                            color = WordwayColors.InkOnDark,
                                                            textAlign = TextAlign.Center,
                                                        )
                                                    }
                                                } else {
                                                    WordwayText(
                                                        text = guidanceText,
                                                        style = WordwayDesign.typography.labelChip,
                                                        color = WordwayColors.InkOnDark,
                                                        textAlign = TextAlign.Center,
                                                    )
                                                }
                                            }

                                            if (showReticle) {
                                                Box(modifier = Modifier.size(reticleSize)) {
                                                    ViewfinderReticleCanvas(
                                                        accentColor =
                                                            if (isListening) {
                                                                WordwayColors.BrandTangerine
                                                            } else {
                                                                Color.White.copy(alpha = 0.86f)
                                                            },
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }

                            val isOfflineAiInitializingDock =
                                learnerState.processingMode == ProcessingMode.OFFLINE &&
                                    askState.isOfflineCoreReady &&
                                    offlineAiWarmupState == OfflineAiWarmupState.INITIALIZING
                            val animatedBottomClearanceDp by animateDpAsState(
                                targetValue = if (hideBottomBar) 8.dp else 92.dp,
                                animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing),
                                label = "cameraDockBottomClearance",
                            )
                            ThreeStyleCameraDock(
                                inputStyle = inputStyle,
                                isImeVisible = isImeVisible,
                                isListening = isListening,
                                isCapturing = isCapturingPhoto,
                                isOfflineAiInitializing = isOfflineAiInitializingDock,
                                liveTranscript = liveAsrPartial,
                                liveWaveformLevel = liveWaveformLevel,
                                hasAnchoredPhoto = hasAnchoredPhoto,
                                textQuestion = inlineQuestionText,
                                targetLanguageName = targetLanguageName,
                                statusNotice = askState.statusNoticeVi,
                                bottomClearanceDp = animatedBottomClearanceDp,
                                onSelectStyle = { nextStyle ->
                                    if (nextStyle != inputStyle) {
                                        cancelActiveVoiceCapture()
                                        core.playSoundEffect(SoundCue.TAP)
                                        WordwayAndroidHaptics.performTap(view, hapticsEnabled)
                                        flowCoordinator.selectStyle(nextStyle)
                                    }
                                },
                                onCancelListening = { cancelActiveVoiceCapture() },
                                onTapPhotoShutter = { triggerPhotoShutter() },
                                onTapVoiceMic = { triggerVoiceCapture(isFollowUp = false) },
                                onOpenGallery = { onPickGalleryPhoto() },
                                onTextQuestionChange = { inlineQuestionText = it },
                                onSubmitTextAsk = {
                                    val prompt = inlineQuestionText.trim()
                                    if (prompt.isNotEmpty() && !isStreaming && !isCapturingPhoto) {
                                        if (!ensureAllModelsReadyOrShowNotice()) {
                                            return@ThreeStyleCameraDock
                                        }
                                        core.playSoundEffect(SoundCue.TAP)
                                        WordwayAndroidHaptics.performTap(view, hapticsEnabled)
                                        captureLiveSnapshot()
                                        inlineQuestionText = ""
                                        scope.launch {
                                            flowCoordinator.submitTextAsk(
                                                questionText = prompt,
                                                includePhoto = true,
                                                isFollowUp = false,
                                            )
                                        }
                                    }
                                },
                            )
                        }
                }
            }
        }

        WordwayCelebrationBurst(triggerKey = askState.saveBurstNonce)
    }

    // Unified Camera Options Bottom Sheet (AI Processing Mode, Target Language, Persona)
    if (showCameraOptionsSheet) {
        val activeLanguage = learnerState.activeTrack?.targetLanguage ?: TargetLanguage.EN
        val isOffline = learnerState.processingMode == ProcessingMode.OFFLINE
        WordwayBottomSheet(
            title = "Tùy chọn chụp",
            subtitle = "Chế độ AI, ngôn ngữ và phong cách gia sư",
            onDismissRequest = { showCameraOptionsSheet = false },
            badgeIcon = WordwayIconGlyph.SETTINGS,
            headerTint = WordwayColors.HeroPeachBg,
        ) {
            WordwayText(
                text = "Chế độ xử lý AI",
                style = WordwayDesign.typography.titleSmall,
                color = WordwayColors.InkPrimary,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                CameraOptionPillCard(
                    title = "Ngoại tuyến",
                    subtitle = "Trên máy",
                    selected = isOffline,
                    onClick = {
                        core.playSoundEffect(SoundCue.TAP)
                        WordwayAndroidHaptics.performTap(view, hapticsEnabled)
                        when (val res = core.learner.setProcessingMode(ProcessingMode.OFFLINE)) {
                            is LearnerMutationOutcome.Succeeded -> Unit
                            is LearnerMutationOutcome.Failed -> onShowError(res.messageVi)
                        }
                        if (learnerState.isCloudConsentActive) {
                            scope.launch { core.learner.withdrawCloudConsent() }
                        }
                        showCameraOptionsSheet = false
                    },
                    modifier = Modifier.weight(1f),
                )
                CameraOptionPillCard(
                    title = "AI đám mây",
                    subtitle = "Nhanh khi có mạng",
                    selected = !isOffline,
                    onClick = {
                        core.playSoundEffect(SoundCue.TAP)
                        WordwayAndroidHaptics.performTap(view, hapticsEnabled)
                        showCameraOptionsSheet = false
                        CloudConsentGate.requestCloudProcessing(core = core, onError = onShowError)
                    },
                    modifier = Modifier.weight(1f),
                )
            }

            WordwayDivider()
            WordwayText(
                text = "Ngôn ngữ đang học",
                style = WordwayDesign.typography.titleSmall,
                color = WordwayColors.InkPrimary,
            )
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                WordwayDisplayLabels.supportedV1TargetLanguages.forEach { lang ->
                    val existing = learnerState.tracks.firstOrNull { it.targetLanguage == lang }
                    CameraLanguageFlagChip(
                        language = lang,
                        selected = activeLanguage == lang,
                        onClick = {
                            core.playSoundEffect(SoundCue.TAP)
                            WordwayAndroidHaptics.performTap(view, hapticsEnabled)
                            core.ttsOrchestrator?.stop()
                            val outcome =
                                if (existing != null) {
                                    core.learner.switchActiveTrack(existing.id)
                                } else {
                                    core.learner.createTrack(targetLanguage = lang, level = Level.A1)
                                }
                            when (outcome) {
                                is TrackMutationOutcome.Succeeded -> Unit
                                is TrackMutationOutcome.Failed -> onShowError(outcome.messageVi)
                            }
                        },
                    )
                }
            }

            WordwayDivider()
            WordwayText(
                text = "Phong cách gia sư",
                style = WordwayDesign.typography.titleSmall,
                color = WordwayColors.InkPrimary,
            )
            Persona.entries.forEach { option ->
                AskPickerOptionRow(
                    title = option.displayNameVi,
                    subtitle = option.descriptionVi,
                    selected = learnerState.learner.persona == option,
                    unselectedGlyph = WordwayIconGlyph.CHAT_BUBBLE,
                    onClick = {
                        core.playSoundEffect(SoundCue.TAP)
                        WordwayAndroidHaptics.performTap(view, hapticsEnabled)
                        core.learner.setPersona(option)
                        showCameraOptionsSheet = false
                    },
                )
            }
        }
    }

    // Interactive MagicTouch Sticker & Object Crop Sheet
    val rawUriForCrop = askState.rawPhotoUri
    if (showCropSheet && rawUriForCrop != null) {
        WordwayPhotoCropSheet(
            sourcePhotoUri = rawUriForCrop,
            photoCompressor = photoCompressor,
            batterySaver = learnerState.learner.batterySaver,
            initialCrop = activeCropRect,
            stickerProcessor = stickerProcessor,
            onDismiss = { showCropSheet = false },
            onCropApplied = { croppedUri, appliedRect ->
                val previousCropped = askState.croppedPhotoUri
                val isUnsaved = askState.savedCardIdsByTerm.isEmpty()
                showCropSheet = false
                activeCropRect = appliedRect
                askSession.applyManualCrop(croppedUri)
                if (isUnsaved && previousCropped != null && previousCropped != croppedUri) {
                    scope.launch(Dispatchers.IO) {
                        photoCompressor.deleteUnreferencedPhoto(previousCropped)
                    }
                }
            },
            onStickerApplied = { stickerUri, appliedRect ->
                val previousSticker = askState.stickerPhotoUri
                val isUnsaved = askState.savedCardIdsByTerm.isEmpty()
                showCropSheet = false
                activeCropRect = appliedRect
                askSession.applyManualSticker(stickerUri)
                if (isUnsaved && previousSticker != null && previousSticker != stickerUri) {
                    scope.launch(Dispatchers.IO) {
                        stickerProcessor.deleteUnreferencedSticker(previousSticker)
                    }
                }
            },
        )
    }

    // Duplicate Sense Confirmation Dialog
    askState.pendingDuplicate?.let { dup ->
        WordwayDialog(
            title = "Từ '${dup.existingTerm}' đã có trong Bộ thẻ",
            onDismissRequest = { askSession.dismissPendingDuplicate() },
            confirmText = "Tạo thẻ nghĩa mới",
            confirmTone = WordwayButtonTone.BURNT_ORANGE,
            onConfirm = { askSession.resolvePendingDuplicate(createSeparateSense = true) },
            dismissText = "Gộp vào thẻ cũ",
            onDismissAction = { askSession.resolvePendingDuplicate(createSeparateSense = false) },
            badgePose = WordwayMascotPose.CARDS,
            headerTint = WordwayColors.HeroPeachBg,
        ) {
            WordwayText(
                text =
                    "Nghĩa cũ: '${dup.existingSense}'. Tạo thẻ riêng cho '${dup.candidate.sense}' hay gộp vào thẻ cũ?",
                style = WordwayDesign.typography.bodyMedium,
                color = WordwayColors.InkSecondary,
            )
        }
    }
}

@Composable
private fun CameraOptionPillCard(
    title: String,
    subtitle: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val bg = if (selected) WordwayColors.HeroPeachBg else WordwayColors.CanvasCream
    val border = if (selected) WordwayColors.ActionOrangePrimary else WordwayColors.BorderCrisp
    Column(
        modifier =
            modifier
                .clip(RoundedCornerShape(16.dp))
                .background(bg)
                .border(if (selected) 2.dp else 1.5.dp, border, RoundedCornerShape(16.dp))
                .clickable(onClick = onClick)
                .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        WordwayText(
            text = title,
            style = WordwayDesign.typography.titleSmall,
            color = if (selected) WordwayColors.ActionOrangePrimary else WordwayColors.InkPrimary,
            maxLines = 1,
        )
        WordwayText(
            text = subtitle,
            style = WordwayDesign.typography.labelNav,
            color = WordwayColors.InkSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun AskPickerOptionRow(
    title: String,
    subtitle: String?,
    selected: Boolean,
    unselectedGlyph: WordwayIconGlyph,
    onClick: () -> Unit,
) {
    val bg = if (selected) WordwayColors.HeroPeachBg else WordwayColors.CanvasCream
    val border = if (selected) WordwayColors.ActionOrangePrimary else WordwayColors.BorderCrisp
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .background(bg)
                .border(if (selected) 2.dp else 1.5.dp, border, RoundedCornerShape(18.dp))
                .clickable(onClick = onClick)
                .padding(14.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier =
                Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(
                        if (selected) WordwayColors.ActionOrangePrimary else WordwayColors.SurfaceElevated,
                    ),
            contentAlignment = Alignment.Center,
        ) {
            WordwayIcon(
                glyph = if (selected) WordwayIconGlyph.CHECK else unselectedGlyph,
                tint = if (selected) WordwayColors.InkOnDark else WordwayColors.ActionOrangePrimary,
                modifier = Modifier.size(18.dp),
            )
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            WordwayText(
                text = title,
                style = WordwayDesign.typography.titleSmall,
                color = WordwayColors.InkPrimary,
            )
            subtitle?.takeIf { it.isNotBlank() }?.let { desc ->
                WordwayText(
                    text = desc,
                    style = WordwayDesign.typography.bodySmall,
                    color = WordwayColors.InkSecondary,
                )
            }
        }
    }
}

@Composable
private fun PointAndSpeakTopBar(
    learnerState: LearnerSlice,
    showReturnToCameraChip: Boolean,
    canEditAnchoredCrop: Boolean,
    onOpenCameraOptions: () -> Unit,
    onReturnToLiveCamera: () -> Unit,
    onEditAnchoredCrop: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        val activeLang = learnerState.activeTrack?.targetLanguage ?: TargetLanguage.EN
        val isOffline = learnerState.processingMode == ProcessingMode.OFFLINE
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier =
                    Modifier
                        .heightIn(min = 38.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(WordwayColors.CameraGlass)
                        .border(1.dp, WordwayColors.CameraGlassStroke, RoundedCornerShape(999.dp))
                        .semantics { contentDescription = "Ngôn ngữ và chế độ AI" }
                        .clickable(onClick = onOpenCameraOptions)
                        .padding(horizontal = 12.dp, vertical = 7.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                WordwayLanguageFlagIcon(
                    language = activeLang,
                    modifier = Modifier.size(width = 24.dp, height = 17.dp),
                )
                WordwayText(
                    text = WordwayDisplayLabels.targetLanguageNameVi(activeLang),
                    style = WordwayDesign.typography.labelChip.copy(fontSize = 13.sp),
                    color = WordwayColors.InkOnDark,
                    maxLines = 1,
                )
                Box(
                    modifier =
                        Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(if (isOffline) WordwayColors.MeadowMid else WordwayColors.BrandTangerine),
                )
            }

            Box(
                modifier =
                    Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(WordwayColors.CameraGlass)
                        .border(1.dp, WordwayColors.CameraGlassStroke, CircleShape)
                        .semantics { contentDescription = "Tùy chọn chụp" }
                        .clickable(onClick = onOpenCameraOptions),
                contentAlignment = Alignment.Center,
            ) {
                WordwayIcon(
                    glyph = WordwayIconGlyph.SETTINGS,
                    tint = WordwayColors.InkOnDark,
                    modifier = Modifier.size(18.dp),
                )
            }
        }

        if (showReturnToCameraChip || canEditAnchoredCrop) {
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (showReturnToCameraChip) {
                    WordwayTonalChip(
                        text = "Quay lại camera",
                        icon = WordwayIconGlyph.CAMERA,
                        selected = true,
                        onClick = onReturnToLiveCamera,
                    )
                }
                if (canEditAnchoredCrop) {
                    WordwayTonalChip(
                        text = "Cắt lại vật thể",
                        icon = WordwayIconGlyph.EDIT,
                        selected = false,
                        onClick = onEditAnchoredCrop,
                    )
                }
            }
        }
    }
}

@Composable
private fun ThreeStyleCameraDock(
    inputStyle: AskInputStyle,
    isImeVisible: Boolean,
    isListening: Boolean,
    isCapturing: Boolean,
    isOfflineAiInitializing: Boolean = false,
    liveTranscript: String,
    liveWaveformLevel: Float,
    hasAnchoredPhoto: Boolean,
    textQuestion: String,
    targetLanguageName: String,
    statusNotice: String?,
    bottomClearanceDp: androidx.compose.ui.unit.Dp,
    onSelectStyle: (AskInputStyle) -> Unit,
    onCancelListening: () -> Unit,
    onTapPhotoShutter: () -> Unit,
    onTapVoiceMic: () -> Unit,
    onOpenGallery: () -> Unit,
    onTextQuestionChange: (String) -> Unit,
    onSubmitTextAsk: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime))
                .padding(start = 16.dp, end = 16.dp, bottom = bottomClearanceDp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(if (isImeVisible) 6.dp else 10.dp),
    ) {
        statusNotice?.let { msg ->
            Box(
                modifier =
                    Modifier
                        .clip(RoundedCornerShape(16.dp))
                        .background(WordwayColors.CameraGlass)
                        .border(1.dp, WordwayColors.CameraGlassStroke, RoundedCornerShape(16.dp))
                        .padding(horizontal = 14.dp, vertical = 8.dp),
            ) {
                WordwayText(
                    text = msg,
                    style = WordwayDesign.typography.bodySmall,
                    color = WordwayColors.InkOnDark,
                    textAlign = TextAlign.Center,
                )
            }
        }

        // Live ASR transcript & rolling voice level bar while listening in VOICE style (auto-endpoints on silence)
        if (isListening) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                WordwayText(
                    text = liveTranscript.ifBlank { "Đang nghe... nói xong tự xử lý" },
                    style = WordwayDesign.typography.titleMedium,
                    color = WordwayColors.InkOnDark,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(28.dp))
                            .background(WordwayColors.CameraGlass)
                            .border(1.5.dp, WordwayColors.BrandTangerine, RoundedCornerShape(28.dp))
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Box(
                        modifier =
                            Modifier
                                .size(44.dp)
                                .clip(CircleShape)
                                .background(WordwayColors.DangerPrimary)
                                .semantics { contentDescription = "Hủy nghe giọng nói" }
                                .clickable(onClick = onCancelListening),
                        contentAlignment = Alignment.Center,
                    ) {
                        WordwayIcon(
                            glyph = WordwayIconGlyph.CLOSE,
                            tint = WordwayColors.InkOnDark,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    LiveVoiceWaveformBar(
                        amplitude = liveWaveformLevel,
                        isActive = true,
                        modifier = Modifier.weight(1f).height(36.dp),
                    )
                }
            }
        }

        // Compact 3-Style Pill Selector: `Chụp` · `Nói` · `Nhập` stays reachable right above the composer when IME is open
        AskInputStylePillBar(
            selectedStyle = inputStyle,
            compact = isImeVisible,
            onSelectStyle = onSelectStyle,
        )

        // Fixed-height action stage keeps the 3-style pill bar anchored at the exact same Y
        // across Chụp, Nói, and Nhập when IME is closed (zero 88dp jump).
        Box(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .then(if (isImeVisible) Modifier else Modifier.heightIn(min = 128.dp)),
            contentAlignment = Alignment.Center,
        ) {
            when (inputStyle) {
                AskInputStyle.PHOTO -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CameraDockRoundAction(
                            glyph = WordwayIconGlyph.PHOTO,
                            label = "Thư viện",
                            highlighted = hasAnchoredPhoto,
                            onClick = onOpenGallery,
                            modifier = Modifier.weight(1f),
                        )

                        // Center Hero: Crisp double-ring Photo Shutter button
                        Column(
                            modifier = Modifier.weight(1.4f),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Box(
                                modifier =
                                    Modifier
                                        .size(78.dp)
                                        .clip(CircleShape)
                                        .background(Color.White.copy(alpha = 0.22f))
                                        .border(3.dp, Color.White, CircleShape)
                                        .padding(6.dp)
                                        .semantics { contentDescription = "Chụp ảnh hỏi từ ngay" }
                                        .clickable(enabled = !isCapturing, onClick = onTapPhotoShutter),
                                contentAlignment = Alignment.Center,
                            ) {
                                Box(
                                    modifier =
                                        Modifier
                                            .fillMaxSize()
                                            .clip(CircleShape)
                                            .background(WordwayColors.BrandTangerine),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    WordwayIcon(
                                        glyph = WordwayIconGlyph.CAMERA,
                                        tint = WordwayColors.InkPrimary,
                                        modifier = Modifier.size(30.dp),
                                    )
                                }
                            }
                            WordwayText(
                                text =
                                    when {
                                        isCapturing -> "Đang chụp..."
                                        isOfflineAiInitializing -> "Đang bật AI..."
                                        else -> "Chụp ngay"
                                    },
                                style = WordwayDesign.typography.labelNav,
                                color = WordwayColors.InkOnDark,
                            )
                        }

                        // Equal-width spacer keeps the hero capture orb centered symmetrically (matching iOS).
                        Spacer(modifier = Modifier.weight(1f))
                    }
                }

                AskInputStyle.VOICE -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CameraDockRoundAction(
                            glyph = WordwayIconGlyph.PHOTO,
                            label = "Thư viện",
                            highlighted = hasAnchoredPhoto,
                            onClick = onOpenGallery,
                            modifier = Modifier.weight(1f),
                        )

                        // Center Hero: Voice Mic button (captures frame BEFORE ASR starts!)
                        Column(
                            modifier = Modifier.weight(1.4f),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Box(
                                modifier =
                                    Modifier
                                        .size(78.dp)
                                        .clip(CircleShape)
                                        .background(
                                            if (isListening) {
                                                WordwayColors.ActionGreenPrimary
                                            } else {
                                                WordwayColors.ActionOrangePrimary
                                            },
                                        ).border(3.dp, Color.White, CircleShape)
                                        .semantics {
                                            contentDescription =
                                                if (isListening) "Dừng nghe câu hỏi" else "Chạm để nói câu hỏi"
                                        }.clickable(enabled = !isCapturing, onClick = onTapVoiceMic),
                                contentAlignment = Alignment.Center,
                            ) {
                                WordwayIcon(
                                    glyph = WordwayIconGlyph.MIC,
                                    tint = WordwayColors.InkOnDark,
                                    modifier = Modifier.size(32.dp),
                                )
                            }
                            WordwayText(
                                text = if (isListening) "Đang nghe..." else "Chạm để nói",
                                style = WordwayDesign.typography.labelNav,
                                color = WordwayColors.InkOnDark,
                            )
                        }

                        // Equal-width spacer keeps the hero voice orb centered symmetrically (matching iOS).
                        Spacer(modifier = Modifier.weight(1f))
                    }
                }

                AskInputStyle.TEXT -> {
                    CompactInlineTextComposer(
                        text = textQuestion,
                        onTextChange = onTextQuestionChange,
                        targetLanguageName = targetLanguageName,
                        hasAnchoredPhoto = hasAnchoredPhoto,
                        isSending = isCapturing,
                        onOpenGallery = onOpenGallery,
                        onSubmit = onSubmitTextAsk,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}

@Composable
private fun AskInputStylePillBar(
    selectedStyle: AskInputStyle,
    compact: Boolean = false,
    onSelectStyle: (AskInputStyle) -> Unit,
) {
    val outerShape = RoundedCornerShape(999.dp)
    Row(
        modifier =
            Modifier
                .clip(outerShape)
                .background(WordwayColors.CameraGlass)
                .border(1.2.dp, WordwayColors.CameraGlassStroke, outerShape)
                .padding(if (compact) 3.dp else 4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AskInputStyle.entries.forEach { style ->
            val selected = style == selectedStyle
            val glyph =
                when (style) {
                    AskInputStyle.PHOTO -> WordwayIconGlyph.CAMERA
                    AskInputStyle.VOICE -> WordwayIconGlyph.MIC
                    AskInputStyle.TEXT -> WordwayIconGlyph.KEYBOARD
                }
            val pillShape = RoundedCornerShape(999.dp)
            Row(
                modifier =
                    Modifier
                        .heightIn(min = 44.dp)
                        .clip(pillShape)
                        .background(if (selected) WordwayColors.BrandTangerine else Color.Transparent)
                        .semantics { contentDescription = "Kiểu hỏi: ${style.labelVi}" }
                        .clickable { onSelectStyle(style) }
                        .padding(
                            horizontal = if (compact) 12.dp else 14.dp,
                            vertical = if (compact) 6.dp else 8.dp,
                        ),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                WordwayIcon(
                    glyph = glyph,
                    tint = if (selected) WordwayColors.InkPrimary else WordwayColors.InkOnDark,
                    modifier = Modifier.size(16.dp),
                )
                WordwayText(
                    text = style.labelVi,
                    style = WordwayDesign.typography.labelChip,
                    fontWeight = if (selected) FontWeight.ExtraBold else FontWeight.SemiBold,
                    color = if (selected) WordwayColors.InkPrimary else WordwayColors.InkOnDark,
                )
            }
        }
    }
}

@Composable
private fun CompactInlineTextComposer(
    text: String,
    onTextChange: (String) -> Unit,
    targetLanguageName: String,
    hasAnchoredPhoto: Boolean,
    isSending: Boolean,
    onOpenGallery: () -> Unit,
    onSubmit: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cardShape = RoundedCornerShape(26.dp)
    val darkGlassSurface = Color(0xE01A1512)
    val darkGlassBorder = Color.White.copy(alpha = 0.16f)
    val darkFieldSurface = Color.White.copy(alpha = 0.08f)
    val warmCreamInk = Color(0xFFFBF8F3)
    val mutedCreamInk = Color(0xB3FBF8F3)
    val canSend = text.isNotBlank() && !isSending

    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .clip(cardShape)
                .background(darkGlassSurface)
                .border(1.dp, darkGlassBorder, cardShape)
                .padding(horizontal = 8.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier =
                Modifier
                    .size(44.dp)
                    .semantics { contentDescription = "Chọn ảnh từ thư viện" }
                    .clickable(enabled = !isSending, onClick = onOpenGallery),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier =
                    Modifier
                        .size(38.dp)
                        .clip(CircleShape)
                        .background(
                            if (hasAnchoredPhoto) WordwayColors.BrandTangerine else Color.White.copy(alpha = 0.12f),
                        ).border(
                            width = 1.dp,
                            color =
                                if (hasAnchoredPhoto) {
                                    WordwayColors.BrandTangerineBorder
                                } else {
                                    WordwayColors.CameraGlassStroke
                                },
                            shape = CircleShape,
                        ),
                contentAlignment = Alignment.Center,
            ) {
                WordwayIcon(
                    glyph = WordwayIconGlyph.PHOTO,
                    tint = if (hasAnchoredPhoto) WordwayColors.InkPrimary else warmCreamInk,
                    modifier = Modifier.size(18.dp),
                )
            }
        }

        Box(
            modifier =
                Modifier
                    .weight(1f)
                    .heightIn(min = 42.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .background(darkFieldSurface)
                    .border(1.dp, darkGlassBorder, RoundedCornerShape(18.dp))
                    .padding(horizontal = 13.dp, vertical = 9.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            if (text.isEmpty()) {
                WordwayText(
                    text = if (hasAnchoredPhoto) "Hỏi về ảnh này..." else "Hỏi bằng $targetLanguageName...",
                    style = WordwayDesign.typography.bodyMedium,
                    color = mutedCreamInk,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            BasicTextField(
                value = text,
                onValueChange = onTextChange,
                singleLine = true,
                textStyle = WordwayDesign.typography.bodyMedium.copy(color = warmCreamInk),
                cursorBrush = SolidColor(WordwayColors.BrandTangerine),
                modifier = Modifier.fillMaxWidth(),
            )
        }

        Box(
            modifier =
                Modifier
                    .size(44.dp)
                    .semantics { contentDescription = "Gửi câu hỏi" }
                    .clickable(enabled = canSend, onClick = onSubmit),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier =
                    Modifier
                        .size(38.dp)
                        .clip(CircleShape)
                        .background(
                            if (canSend) WordwayColors.ActionOrangePrimary else Color.White.copy(alpha = 0.14f),
                        ),
                contentAlignment = Alignment.Center,
            ) {
                WordwayIcon(
                    glyph = WordwayIconGlyph.FORWARD,
                    tint = if (canSend) WordwayColors.InkOnDark else mutedCreamInk,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
private fun CameraDockRoundAction(
    glyph: WordwayIconGlyph,
    label: String,
    highlighted: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Box(
            modifier =
                Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(
                        if (highlighted) WordwayColors.BrandTangerine else WordwayColors.CameraGlass,
                    ).border(1.5.dp, WordwayColors.CameraGlassStroke, CircleShape)
                    .semantics { contentDescription = label }
                    .clickable(onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            WordwayIcon(
                glyph = glyph,
                tint = if (highlighted) WordwayColors.InkPrimary else WordwayColors.InkOnDark,
                modifier = Modifier.size(21.dp),
            )
        }
        WordwayText(
            text = label,
            style = WordwayDesign.typography.labelNav,
            color = WordwayColors.InkOnDark.copy(alpha = 0.9f),
        )
    }
}

/**
 * Compact dark-glass notice banner + single "Hỏi ảnh mới" button for Queued / Failed Ask phases.
 * Renders ZERO empty vocabulary card shells (`ADR-0012`).
 */
@Composable
private fun AskNoticeOnlyOverlay(
    messageVi: String,
    isError: Boolean,
    onAskNewPhoto: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val accentBorder =
        if (isError) {
            WordwayColors.DangerPrimary.copy(alpha = 0.72f)
        } else {
            WordwayColors.BrandTangerine.copy(alpha = 0.72f)
        }
    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(22.dp))
                    .background(Color(0xE01A1512))
                    .border(1.5.dp, accentBorder, RoundedCornerShape(22.dp))
                    .padding(horizontal = 16.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier =
                    Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(
                            if (isError) {
                                WordwayColors.DangerPrimary.copy(alpha = 0.24f)
                            } else {
                                WordwayColors.BrandTangerine.copy(alpha = 0.24f)
                            },
                        ),
                contentAlignment = Alignment.Center,
            ) {
                WordwayIcon(
                    glyph = if (isError) WordwayIconGlyph.CLOSE else WordwayIconGlyph.SPARKLE,
                    tint = if (isError) Color(0xFFFFB4AB) else WordwayColors.BrandTangerine,
                    modifier = Modifier.size(18.dp),
                )
            }
            WordwayText(
                text = messageVi,
                style = WordwayDesign.typography.bodyMedium,
                color = WordwayColors.InkOnDark,
                modifier = Modifier.weight(1f),
            )
        }

        WordwayPrimaryButton(
            text = "Hỏi ảnh mới",
            icon = WordwayIconGlyph.CAMERA,
            tone = WordwayButtonTone.TANGERINE,
            modifier = Modifier.fillMaxWidth(),
            onClick = onAskNewPhoto,
        )
    }
}

/**
 * Clean 1-Card Ask Result Overlay:
 * - ONE balanced vocabulary card (84dp photo/sticker tile, Term + Level pill + IPA + Sense,
 *   right-aligned close `×` & word speaker buttons, bilingual example + concise note, and the
 *   primary "Lưu vào Bộ thẻ" / "Đã lưu" CTA anchored inside the card footer).
 */
@Composable
private fun SingleVocabAskResultOverlay(
    targetLang: LanguageCode,
    targetLanguage: TargetLanguage,
    persona: Persona,
    processingMode: ProcessingMode,
    segments: List<ResponseSegment>,
    completedResponse: Response?,
    candidates: List<CardCandidate>,
    savedCardIdsByTerm: Map<String, String>,
    cardPhotoBitmap: ImageBitmap?,
    isStickerCardVisual: Boolean,
    canEditCrop: Boolean,
    statusNotice: String?,
    runtimeFallbackNotice: String?,
    ttsState: TtsPlaybackState,
    onEditCrop: () -> Unit,
    onOpenCameraOptions: () -> Unit,
    onDismissRuntimeFallback: () -> Unit,
    onDismissTtsWarning: () -> Unit,
    onReplay: () -> Unit,
    onStopSpeech: () -> Unit,
    onSpeakWord: (String, LanguageCode) -> Unit,
    onSaveCandidate: (CardCandidate) -> Unit,
    onAskNewPhoto: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var selectedCandidateIndex by remember(completedResponse?.responseId, candidates.size) {
        mutableIntStateOf(0)
    }
    val safeIndex =
        if (candidates.isEmpty()) {
            -1
        } else {
            selectedCandidateIndex.coerceIn(0, candidates.lastIndex)
        }
    val activeCandidate = if (safeIndex >= 0) candidates[safeIndex] else null
    val hasTtsWarning = ttsState.warnings.isNotEmpty()
    val explanationNote =
        remember(segments, activeCandidate) {
            WordwayUiTextFormatters.buildDedupedAskNote(segments = segments, candidate = activeCandidate)
        }
    val bubbleAnnotatedText =
        remember(segments, explanationNote, activeCandidate, targetLang) {
            buildAskResultBubbleText(
                segments = segments,
                explanationNote = explanationNote,
                candidate = activeCandidate,
                targetLang = targetLang,
            )
        }
    val toast = LocalWordwayToast.current
    var isNoteExpanded by remember(completedResponse?.responseId, activeCandidate?.term, bubbleAnnotatedText) {
        mutableStateOf(false)
    }
    var isNoteTruncated by remember(completedResponse?.responseId, activeCandidate?.term, bubbleAnnotatedText) {
        mutableStateOf(false)
    }
    var cardVisible by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { cardVisible = true }
    val overlayAlpha by animateFloatAsState(
        targetValue = if (cardVisible) 1f else 0f,
        animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing),
        label = "askResultAlpha",
    )
    val overlaySlidePx by animateFloatAsState(
        targetValue = if (cardVisible) 0f else 48f,
        animationSpec = tween(durationMillis = 240, easing = FastOutSlowInEasing),
        label = "askResultSlide",
    )

    LaunchedEffect(runtimeFallbackNotice) {
        val msg = runtimeFallbackNotice ?: return@LaunchedEffect
        toast.show(msg, WordwayToastKind.INFO)
        onDismissRuntimeFallback()
    }
    LaunchedEffect(statusNotice) {
        val msg = statusNotice ?: return@LaunchedEffect
        toast.show(msg, WordwayToastKind.SUCCESS)
    }

    val darkSheetSurface = Color(0xF51D1917)
    val darkCardSurface = Color(0xFF282320)
    val darkExampleSurface = Color(0xFF332D29)
    val darkSubtleBorder = Color.White.copy(alpha = 0.10f)
    val mutedDarkInk = Color(0xFFB5ACA4)
    val secondaryDarkInk = Color(0xFFD9D1C9)
    val targetLangName = WordwayDisplayLabels.targetLanguageNameVi(targetLanguage)
    val isOffline = processingMode == ProcessingMode.OFFLINE

    Column(
        modifier =
            modifier
                .fillMaxSize()
                .graphicsLayer {
                    alpha = overlayAlpha
                    translationY = overlaySlidePx
                },
    ) {
        // 1. Top Floating Tutor Explanation Bubble (anchored at top over captured scene)
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(start = 14.dp, end = 14.dp, top = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier =
                        Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(WordwayColors.ActionOrangePrimary)
                            .border(1.dp, Color.White.copy(alpha = 0.18f), RoundedCornerShape(999.dp))
                            .semantics { contentDescription = "Phong cách gia sư: ${persona.displayNameVi}" }
                            .clickable(onClick = onOpenCameraOptions)
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    WordwayText(
                        text = persona.displayNameVi,
                        style = WordwayDesign.typography.labelChip,
                        fontWeight = FontWeight.ExtraBold,
                        color = WordwayColors.InkOnDark,
                    )
                }
                Box(
                    modifier =
                        Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(Color(0xD91D5FA8))
                            .border(1.dp, WordwayColors.CameraGlassStroke, RoundedCornerShape(999.dp))
                            .semantics { contentDescription = "Ngôn ngữ: Việt sang $targetLangName" }
                            .clickable(onClick = onOpenCameraOptions)
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        WordwayText(
                            text = "Việt",
                            style = WordwayDesign.typography.labelChip,
                            fontWeight = FontWeight.Bold,
                            color = WordwayColors.InkOnDark,
                        )
                        WordwayIcon(
                            glyph = WordwayIconGlyph.FORWARD,
                            tint = WordwayColors.InkOnDark,
                            strokeWidth = 1.8.dp,
                            modifier = Modifier.size(12.dp),
                        )
                        WordwayText(
                            text = targetLangName,
                            style = WordwayDesign.typography.labelChip,
                            fontWeight = FontWeight.Bold,
                            color = WordwayColors.InkOnDark,
                        )
                    }
                }
            }

            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(22.dp))
                        .background(Color(0xE61A1512))
                        .border(1.dp, WordwayColors.CameraGlassStroke, RoundedCornerShape(22.dp))
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                modifier =
                                    Modifier
                                        .size(7.dp)
                                        .clip(CircleShape)
                                        .background(
                                            if (isOffline) {
                                                WordwayColors.MeadowMid
                                            } else {
                                                WordwayColors.BrandTangerine
                                            },
                                        ),
                            )
                            WordwayText(
                                text = if (isOffline) "AI ngoại tuyến" else "AI đám mây",
                                style = WordwayDesign.typography.labelNav,
                                color = mutedDarkInk,
                                maxLines = 1,
                            )
                        }
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                modifier =
                                    Modifier
                                        .size(7.dp)
                                        .clip(CircleShape)
                                        .background(
                                            if (hasTtsWarning) {
                                                WordwayColors.BrandTangerine
                                            } else {
                                                WordwayColors.MeadowMid
                                            },
                                        ),
                            )
                            WordwayText(
                                text =
                                    if (hasTtsWarning) {
                                        "Chưa có giọng đọc ngoại tuyến"
                                    } else {
                                        "Giọng đọc ngoại tuyến"
                                    },
                                style = WordwayDesign.typography.labelNav,
                                color = mutedDarkInk,
                                maxLines = 1,
                            )
                        }
                    }

                    val completedResp = completedResponse
                    val canReplayResponse = completedResp != null
                    val replayActive =
                        if (completedResp != null) {
                            isTtsResponseActive(
                                ttsState = ttsState,
                                responseId = completedResp.responseId,
                            )
                        } else if (activeCandidate != null) {
                            isTtsUtteranceActive(
                                ttsState = ttsState,
                                text = activeCandidate.term,
                                language = targetLang,
                            )
                        } else {
                            false
                        }
                    if (canReplayResponse || activeCandidate != null) {
                        Box(
                            modifier =
                                Modifier
                                    .size(44.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (replayActive) {
                                            WordwayColors.ActionOrangePrimary
                                        } else {
                                            WordwayColors.AccentBlueInk
                                        },
                                    ).border(1.dp, Color.White.copy(alpha = 0.22f), CircleShape)
                                    .semantics {
                                        contentDescription =
                                            if (replayActive) "Dừng đọc giải thích" else "Nghe giải thích"
                                    }.clickable {
                                        if (replayActive) {
                                            onStopSpeech()
                                        } else if (canReplayResponse) {
                                            onReplay()
                                        } else if (activeCandidate != null) {
                                            onSpeakWord(activeCandidate.term, targetLang)
                                        }
                                    },
                            contentAlignment = Alignment.Center,
                        ) {
                            WordwayIcon(
                                glyph = if (replayActive) WordwayIconGlyph.PAUSE else WordwayIconGlyph.PLAY,
                                tint = WordwayColors.InkOnDark,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }

                Column(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .then(
                                if (isNoteTruncated || isNoteExpanded) {
                                    Modifier.clickable { isNoteExpanded = !isNoteExpanded }
                                } else {
                                    Modifier
                                },
                            ),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    BasicText(
                        text = bubbleAnnotatedText,
                        style = WordwayDesign.typography.bodyMedium.copy(lineHeight = 22.sp),
                        maxLines = if (isNoteExpanded) Int.MAX_VALUE else 4,
                        overflow = TextOverflow.Ellipsis,
                        onTextLayout = { layoutResult ->
                            if (!isNoteExpanded) {
                                isNoteTruncated = layoutResult.hasVisualOverflow
                            }
                        },
                    )
                    if (isNoteTruncated || isNoteExpanded) {
                        WordwayText(
                            text = if (isNoteExpanded) "Thu gọn" else "Xem thêm",
                            style = WordwayDesign.typography.labelChip,
                            fontWeight = FontWeight.Bold,
                            color = WordwayColors.BrandTangerine,
                        )
                    }
                }
            }
        }

        // 2. Open middle stage so captured scene remains clearly visible
        Spacer(modifier = Modifier.weight(1f))

        // 3. Bottom Sheet: "Từ vựng tìm thấy" + tilted sticker/photo card + example + save CTA
        val sheetShape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .clip(sheetShape)
                    .background(darkSheetSurface)
                    .border(1.dp, darkSubtleBorder, sheetShape)
                    .navigationBarsPadding()
                    .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(modifier = Modifier.fillMaxWidth()) {
                WordwayText(
                    text = if (activeCandidate != null) "Từ vựng tìm thấy" else "Giải thích nhanh",
                    style = WordwayDesign.typography.titleMedium,
                    fontWeight = FontWeight.ExtraBold,
                    color = WordwayColors.InkOnDark,
                    modifier = Modifier.align(Alignment.Center),
                )
                ResultCardCloseButton(
                    onClick = onAskNewPhoto,
                    modifier = Modifier.align(Alignment.CenterEnd),
                )
            }

            if (hasTtsWarning) {
                Box(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(Color(0xFF33271D))
                            .border(1.dp, WordwayColors.BrandTangerine.copy(alpha = 0.4f), RoundedCornerShape(14.dp))
                            .clickable(onClick = onDismissTtsWarning)
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    WordwayText(
                        text = "Chưa sẵn sàng giọng đọc ngoại tuyến cho ngôn ngữ này.",
                        style = WordwayDesign.typography.bodySmall,
                        color = WordwayColors.BrandTangerine,
                    )
                }
            }

            if (candidates.size > 1) {
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    candidates.forEachIndexed { idx, candidate ->
                        val isSelected = idx == safeIndex
                        val chipShape = RoundedCornerShape(999.dp)
                        Box(
                            modifier =
                                Modifier
                                    .clip(chipShape)
                                    .background(
                                        if (isSelected) {
                                            WordwayColors.ActionOrangePrimary
                                        } else {
                                            darkExampleSurface
                                        },
                                    ).border(
                                        width = 1.dp,
                                        color =
                                            if (isSelected) {
                                                WordwayColors.BrandTangerine
                                            } else {
                                                darkSubtleBorder
                                            },
                                        shape = chipShape,
                                    ).clickable { selectedCandidateIndex = idx }
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                        ) {
                            WordwayText(
                                text = candidate.term,
                                style = WordwayDesign.typography.labelChip,
                                fontWeight = if (isSelected) FontWeight.ExtraBold else FontWeight.SemiBold,
                                color = WordwayColors.InkOnDark,
                            )
                        }
                    }
                }
            }

            if (activeCandidate != null) {
                val cardShape = RoundedCornerShape(22.dp)
                Column(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .clip(cardShape)
                            .background(darkCardSurface)
                            .border(1.dp, darkSubtleBorder, cardShape)
                            .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        // Tilted sticker / white-bordered photo thumbnail + bottom-right pencil badge
                        Box(
                            modifier =
                                Modifier
                                    .size(88.dp)
                                    .then(
                                        if (canEditCrop) {
                                            Modifier
                                                .semantics {
                                                    contentDescription =
                                                        "Chạm để cắt lại vật thể hoặc tách nhãn dán"
                                                }.clickable(onClick = onEditCrop)
                                        } else {
                                            Modifier
                                        },
                                    ),
                            contentAlignment = Alignment.Center,
                        ) {
                            val visualBoxModifier =
                                Modifier
                                    .size(78.dp)
                                    .graphicsLayer { rotationZ = -2.5f }
                            if (cardPhotoBitmap != null) {
                                if (isStickerCardVisual) {
                                    Box(
                                        modifier = visualBoxModifier,
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Image(
                                            bitmap = cardPhotoBitmap,
                                            contentDescription = activeCandidate.term,
                                            contentScale = ContentScale.Fit,
                                            modifier = Modifier.fillMaxSize(),
                                        )
                                    }
                                } else {
                                    val thumbShape = RoundedCornerShape(14.dp)
                                    Box(
                                        modifier =
                                            visualBoxModifier
                                                .shadow(6.dp, thumbShape)
                                                .clip(thumbShape)
                                                .background(Color.White)
                                                .border(3.dp, Color.White, thumbShape)
                                                .padding(2.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Image(
                                            bitmap = cardPhotoBitmap,
                                            contentDescription = activeCandidate.term,
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier.fillMaxSize().clip(RoundedCornerShape(11.dp)),
                                        )
                                    }
                                }
                            } else {
                                val monogramShape = RoundedCornerShape(16.dp)
                                Box(
                                    modifier =
                                        visualBoxModifier
                                            .shadow(4.dp, monogramShape)
                                            .clip(monogramShape)
                                            .background(WordwayColors.HeroPeachBg)
                                            .border(2.5.dp, Color.White, monogramShape),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    WordwayText(
                                        text = WordwayUiTextFormatters.monogramInitialFor(activeCandidate.term),
                                        style = WordwayDesign.typography.headlineSmall,
                                        fontWeight = FontWeight.ExtraBold,
                                        color = WordwayColors.ActionOrangeInk,
                                        maxLines = 1,
                                    )
                                }
                            }

                            if (canEditCrop) {
                                Box(
                                    modifier =
                                        Modifier
                                            .align(Alignment.BottomEnd)
                                            .size(28.dp)
                                            .shadow(3.dp, CircleShape)
                                            .clip(CircleShape)
                                            .background(Color.White)
                                            .border(1.5.dp, WordwayColors.AccentBlueInk, CircleShape),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    WordwayIcon(
                                        glyph = WordwayIconGlyph.EDIT,
                                        tint = WordwayColors.AccentBlueInk,
                                        modifier = Modifier.size(13.dp),
                                    )
                                }
                            }
                        }

                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            WordwayText(
                                text = activeCandidate.term,
                                style = WordwayDesign.typography.headlineSmall,
                                fontWeight = FontWeight.ExtraBold,
                                color = WordwayColors.InkOnDark,
                            )
                            activeCandidate.phonetic?.takeIf { it.isNotBlank() }?.let { ipa ->
                                WordwayText(
                                    text = ipa,
                                    style = WordwayDesign.typography.bodySmall,
                                    color = mutedDarkInk,
                                )
                            }
                            WordwayText(
                                text = activeCandidate.sense,
                                style = WordwayDesign.typography.titleSmall,
                                color = secondaryDarkInk,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }

                        val wordSpeaking =
                            isTtsUtteranceActive(
                                ttsState = ttsState,
                                text = activeCandidate.term,
                                language = targetLang,
                            )
                        Box(
                            modifier =
                                Modifier
                                    .size(44.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (wordSpeaking) {
                                            WordwayColors.SurfaceWarmActive
                                        } else {
                                            WordwayColors.HeroPeachBg
                                        },
                                    ).border(
                                        width = if (wordSpeaking) 2.dp else 1.5.dp,
                                        color =
                                            if (wordSpeaking) {
                                                WordwayColors.ActionOrangePrimary
                                            } else {
                                                WordwayColors.BorderTonal
                                            },
                                        shape = CircleShape,
                                    ).semantics { contentDescription = "Nghe phát âm từ" }
                                    .clickable {
                                        onSpeakWord(activeCandidate.term, targetLang)
                                    },
                            contentAlignment = Alignment.Center,
                        ) {
                            WordwaySpeakerGlyph(
                                isActive = wordSpeaking,
                                tint = WordwayColors.ActionOrangePrimary,
                                iconSize = 19.dp,
                            )
                        }
                    }

                    // Nested Bilingual Example Container
                    val exampleShape = RoundedCornerShape(16.dp)
                    val highlightedExample =
                        remember(activeCandidate.example.target, activeCandidate.term) {
                            buildHighlightedExampleText(
                                exampleTarget = activeCandidate.example.target,
                                term = activeCandidate.term,
                            )
                        }
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .clip(exampleShape)
                                .background(darkExampleSurface)
                                .border(1.dp, darkSubtleBorder, exampleShape)
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            BasicText(
                                text = highlightedExample,
                                style = WordwayDesign.typography.titleSmall.copy(lineHeight = 20.sp),
                            )
                            WordwayText(
                                text = activeCandidate.example.native,
                                style = WordwayDesign.typography.bodySmall,
                                color = mutedDarkInk,
                            )
                        }
                        val exampleSpeaking =
                            isTtsUtteranceActive(
                                ttsState = ttsState,
                                text = activeCandidate.example.target,
                                language = targetLang,
                            )
                        Box(
                            modifier =
                                Modifier
                                    .size(44.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (exampleSpeaking) {
                                            WordwayColors.ActionOrangePrimary.copy(alpha = 0.42f)
                                        } else {
                                            WordwayColors.ActionOrangePrimary.copy(alpha = 0.24f)
                                        },
                                    ).border(
                                        width = if (exampleSpeaking) 1.5.dp else 1.dp,
                                        color =
                                            if (exampleSpeaking) {
                                                WordwayColors.BrandTangerine
                                            } else {
                                                WordwayColors.BrandTangerine.copy(alpha = 0.45f)
                                            },
                                        shape = CircleShape,
                                    ).semantics { contentDescription = "Nghe câu ví dụ" }
                                    .clickable {
                                        onSpeakWord(activeCandidate.example.target, targetLang)
                                    },
                            contentAlignment = Alignment.Center,
                        ) {
                            WordwaySpeakerGlyph(
                                isActive = exampleSpeaking,
                                tint = WordwayColors.BrandTangerine,
                                iconSize = 18.dp,
                            )
                        }
                    }

                    val isSaved = activeCandidate.term in savedCardIdsByTerm
                    if (isSaved) {
                        Row(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 46.dp)
                                    .clip(RoundedCornerShape(16.dp))
                                    .background(WordwayColors.ActionGreenPrimary)
                                    .border(1.dp, WordwayColors.ActionGreenLip, RoundedCornerShape(16.dp))
                                    .padding(horizontal = 16.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            WordwayIcon(
                                glyph = WordwayIconGlyph.CHECK,
                                tint = WordwayColors.InkOnDark,
                                modifier = Modifier.size(18.dp),
                            )
                            WordwayText(
                                text = "Đã lưu",
                                style = WordwayDesign.typography.labelButton,
                                fontWeight = FontWeight.ExtraBold,
                                color = WordwayColors.InkOnDark,
                            )
                        }
                    } else {
                        WordwayPrimaryButton(
                            text = "Lưu vào Bộ thẻ",
                            icon = WordwayIconGlyph.CHECK,
                            tone = WordwayButtonTone.BURNT_ORANGE,
                            compact = true,
                            modifier = Modifier.fillMaxWidth(),
                            onClick = { onSaveCandidate(activeCandidate) },
                        )
                    }
                }
            } else {
                WordwayPrimaryButton(
                    text = "Hỏi ảnh mới",
                    icon = WordwayIconGlyph.CAMERA,
                    tone = WordwayButtonTone.BURNT_ORANGE,
                    compact = true,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = onAskNewPhoto,
                )
            }
        }
    }
}

private fun buildAskResultBubbleText(
    segments: List<ResponseSegment>,
    explanationNote: String?,
    candidate: CardCandidate?,
    targetLang: LanguageCode,
): AnnotatedString =
    buildAnnotatedString {
        if (segments.isNotEmpty()) {
            val noLeadingSpaceChars =
                setOf('.', ',', '!', '?', ';', ':', ')', ']', '}', '。', '、', '！', '？', '」', '』', '】')
            var prevTrailingChar: Char? = null
            segments.forEachIndexed { idx, seg ->
                val text = seg.text.trim()
                if (text.isEmpty()) return@forEachIndexed
                if (idx > 0 && prevTrailingChar != null) {
                    val firstChar = text.first()
                    val needsSpace =
                        firstChar !in noLeadingSpaceChars &&
                            prevTrailingChar !in setOf('(', '[', '{', '「', '『', '【', ' ')
                    if (needsSpace) append(' ')
                }
                if (seg.lang == targetLang) {
                    withStyle(
                        SpanStyle(
                            color = WordwayColors.BrandTangerine,
                            fontWeight = FontWeight.ExtraBold,
                        ),
                    ) {
                        append(text)
                    }
                } else {
                    withStyle(SpanStyle(color = WordwayColors.InkOnDark)) {
                        append(text)
                    }
                }
                prevTrailingChar = text.lastOrNull()
            }
        } else if (!explanationNote.isNullOrBlank()) {
            withStyle(SpanStyle(color = WordwayColors.InkOnDark)) {
                append(explanationNote)
            }
        } else if (candidate != null) {
            withStyle(SpanStyle(color = WordwayColors.InkOnDark)) {
                append("Đây là ")
            }
            withStyle(
                SpanStyle(
                    color = WordwayColors.BrandTangerine,
                    fontWeight = FontWeight.ExtraBold,
                ),
            ) {
                append(candidate.term)
            }
            withStyle(SpanStyle(color = WordwayColors.InkOnDark)) {
                append(" (${candidate.sense}).")
            }
        }
    }

private fun buildHighlightedExampleText(
    exampleTarget: String,
    term: String,
): AnnotatedString =
    buildAnnotatedString {
        val cleanTerm = term.trim()
        val matchIdx =
            if (cleanTerm.isNotEmpty()) {
                exampleTarget.indexOf(cleanTerm, ignoreCase = true)
            } else {
                -1
            }
        if (matchIdx < 0) {
            withStyle(SpanStyle(color = WordwayColors.InkOnDark, fontWeight = FontWeight.SemiBold)) {
                append(exampleTarget)
            }
            return@buildAnnotatedString
        }
        if (matchIdx > 0) {
            withStyle(SpanStyle(color = WordwayColors.InkOnDark, fontWeight = FontWeight.SemiBold)) {
                append(exampleTarget.substring(0, matchIdx))
            }
        }
        withStyle(SpanStyle(color = WordwayColors.BrandTangerine, fontWeight = FontWeight.ExtraBold)) {
            append(exampleTarget.substring(matchIdx, matchIdx + cleanTerm.length))
        }
        val endIdx = matchIdx + cleanTerm.length
        if (endIdx < exampleTarget.length) {
            withStyle(SpanStyle(color = WordwayColors.InkOnDark, fontWeight = FontWeight.SemiBold)) {
                append(exampleTarget.substring(endIdx))
            }
        }
    }

@Composable
private fun ResultCardCloseButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier =
            modifier
                .size(44.dp)
                .clip(CircleShape)
                .semantics { contentDescription = "Đóng kết quả" }
                .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier =
                Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.12f))
                    .border(1.dp, Color.White.copy(alpha = 0.16f), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            WordwayIcon(
                glyph = WordwayIconGlyph.CLOSE,
                tint = WordwayColors.InkOnDark,
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

@Composable
private fun LiveVoiceWaveformBar(
    amplitude: Float,
    modifier: Modifier = Modifier,
    isActive: Boolean = true,
) {
    val currentAmp by rememberUpdatedState(amplitude.coerceIn(0f, 1f))
    val samples = remember { mutableStateListOf<Float>().apply { repeat(15) { add(0.12f) } } }
    LaunchedEffect(isActive) {
        if (!isActive) {
            for (i in samples.indices) {
                samples[i] = 0.12f
            }
            return@LaunchedEffect
        }
        while (true) {
            val target = currentAmp.coerceIn(0.12f, 1f)
            if (samples.isNotEmpty()) {
                samples.removeAt(0)
            }
            samples.add(target)
            delay(55L)
        }
    }
    Canvas(modifier = modifier) {
        val barCount = samples.size.coerceAtLeast(1)
        val spacing = size.width / (barCount + 1)
        val centerY = size.height / 2f
        val barWidth = 3.2.dp.toPx()
        for (i in 0 until barCount) {
            val x = spacing * (i + 1)
            val lvl = samples[i].coerceIn(0.10f, 1f)
            val halfH = (size.height * 0.44f * lvl).coerceAtLeast(3.dp.toPx())
            val color =
                if (lvl > 0.25f) {
                    WordwayColors.BrandTangerine
                } else {
                    Color.White.copy(alpha = 0.72f)
                }
            drawLine(
                color = color,
                start = Offset(x, centerY - halfH),
                end = Offset(x, centerY + halfH),
                strokeWidth = barWidth,
                cap = StrokeCap.Round,
            )
        }
    }
}

@Composable
private fun ViewfinderReticleCanvas(accentColor: Color) {
    Canvas(modifier = Modifier.fillMaxSize()) {
        val stroke = 3.2.dp.toPx()
        val corner = 28.dp.toPx()
        val w = size.width
        val h = size.height
        drawLine(accentColor, Offset(0f, corner), Offset(0f, 0f), stroke, StrokeCap.Round)
        drawLine(accentColor, Offset(0f, 0f), Offset(corner, 0f), stroke, StrokeCap.Round)
        drawLine(accentColor, Offset(w - corner, 0f), Offset(w, 0f), stroke, StrokeCap.Round)
        drawLine(accentColor, Offset(w, 0f), Offset(w, corner), stroke, StrokeCap.Round)
        drawLine(accentColor, Offset(0f, h - corner), Offset(0f, h), stroke, StrokeCap.Round)
        drawLine(accentColor, Offset(0f, h), Offset(corner, h), stroke, StrokeCap.Round)
        drawLine(accentColor, Offset(w - corner, h), Offset(w, h), stroke, StrokeCap.Round)
        drawLine(accentColor, Offset(w, h - corner), Offset(w, h), stroke, StrokeCap.Round)
    }
}

@Composable
private fun FirstRunOfflineModelOnboardingCard(
    core: WordwayCore,
    isCloudConfigured: Boolean,
    onOpenSettings: () -> Unit,
    onShowError: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val modelPacksState by core.modelPacks.state.collectAsState()

    ModelPackPromptDialog(
        prompt = modelPacksState.activePrompt,
        onResolve = { choice -> core.modelPacks.resolvePrompt(choice) },
    )

    val banner = modelPacksState.offlineSetupBanner
    if (banner is OfflineSetupBannerState.Hidden) {
        return
    }

    val totalBytes =
        when (banner) {
            is OfflineSetupBannerState.NeedsDownload -> banner.totalBytes
            is OfflineSetupBannerState.Downloading -> banner.totalBytes
            is OfflineSetupBannerState.Verifying -> banner.totalBytes
            OfflineSetupBannerState.Hidden -> 0L
        }
    val totalSizeLabel = WordwayDisplayLabels.formatBytesVi(totalBytes)

    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(24.dp))
                .background(WordwayColors.SurfaceElevated.copy(alpha = 0.96f))
                .border(2.dp, WordwayColors.BorderCrisp, RoundedCornerShape(24.dp))
                .padding(horizontal = 18.dp, vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        WordwayMascotView(
            pose = WordwayMascotPose.CAMERA,
            height = 78.dp,
            animated = true,
            showShadow = false,
        )
        WordwayText(
            text = "Tải gói AI để học ngoại tuyến",
            style = WordwayDesign.typography.titleMedium,
            color = WordwayColors.InkPrimary,
            textAlign = TextAlign.Center,
        )
        WordwayText(
            text = "Tải 1 lần qua Wi-Fi ($totalSizeLabel) để hỏi từ ngoại tuyến.",
            style = WordwayDesign.typography.bodySmall,
            color = WordwayColors.InkSecondary,
            textAlign = TextAlign.Center,
        )

        when (banner) {
            OfflineSetupBannerState.Hidden -> Unit
            is OfflineSetupBannerState.Verifying -> {
                WordwayProgressBar(
                    progress = 1f,
                    fillColor = WordwayColors.ActionGreenPrimary,
                )
                WordwayText(
                    text = WordwayUiTextFormatters.formatPackVerifyStatusVi(banner.statusDetailVi),
                    style = WordwayDesign.typography.labelChip.copy(fontFeatureSettings = "tnum"),
                    color = WordwayColors.PamGoodInk,
                    textAlign = TextAlign.Center,
                )
                WordwaySecondaryButton(
                    text = "Tạm dừng tải",
                    compact = true,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = { core.modelPacks.pauseDownload(banner.packId) },
                )
            }
            is OfflineSetupBannerState.Downloading -> {
                WordwayProgressBar(
                    progress = banner.progressFraction,
                    fillColor = WordwayColors.ActionOrangePrimary,
                )
                val downloadedLabel = WordwayDisplayLabels.formatBytesVi(banner.downloadedBytes)
                val totalLabel = WordwayDisplayLabels.formatBytesVi(banner.totalBytes)
                val statusTail =
                    WordwayUiTextFormatters.formatPackDownloadStatusVi(
                        statusDetailVi = banner.statusDetailVi,
                        speedBytesPerSec = banner.speedBytesPerSec,
                        etaSeconds = banner.etaSeconds,
                    )
                WordwayText(
                    text = "${banner.percent}% ($downloadedLabel / $totalLabel) $statusTail",
                    style = WordwayDesign.typography.labelChip.copy(fontFeatureSettings = "tnum"),
                    color = WordwayColors.InkSecondary,
                    textAlign = TextAlign.Center,
                )
                WordwaySecondaryButton(
                    text = "Tạm dừng tải",
                    compact = true,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = { core.modelPacks.pauseDownload(banner.packId) },
                )
            }
            is OfflineSetupBannerState.NeedsDownload -> {
                if (banner.downloadedBytes > 0L && banner.totalBytes > 0L) {
                    val resumeFraction = downloadProgressFraction(banner.downloadedBytes, banner.totalBytes)
                    val resumePct = downloadPercent(banner.downloadedBytes, banner.totalBytes)
                    WordwayProgressBar(
                        progress = resumeFraction,
                        fillColor = WordwayColors.ActionOrangePrimary,
                    )
                    WordwayText(
                        text =
                            "${WordwayDisplayLabels.formatBytesVi(banner.downloadedBytes)} / " +
                                "${WordwayDisplayLabels.formatBytesVi(banner.totalBytes)} " +
                                "($resumePct%)",
                        style = WordwayDesign.typography.labelChip.copy(fontFeatureSettings = "tnum"),
                        color = WordwayColors.InkSecondary,
                    )
                }
                banner.errorMessageVi?.takeIf { it.isNotBlank() }?.let { err ->
                    WordwayText(
                        text = err,
                        style = WordwayDesign.typography.bodySmall,
                        color = WordwayColors.DangerInk,
                        textAlign = TextAlign.Center,
                    )
                }
                val ctaText =
                    when {
                        banner.isResume -> "Tiếp tục tải gói AI"
                        !banner.errorMessageVi.isNullOrBlank() -> "Thử tải lại gói AI"
                        else -> "Tải gói AI (~$totalSizeLabel)"
                    }
                WordwayPrimaryButton(
                    text = ctaText,
                    icon = WordwayIconGlyph.FORWARD,
                    tone = WordwayButtonTone.TANGERINE,
                    compact = true,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        when (val res = core.modelPacks.downloadPack(banner.packId)) {
                            is PackDownloadOutcome.Failed -> onShowError(res.messageVi)
                            is PackDownloadOutcome.Started,
                            is PackDownloadOutcome.AlreadyInstalled,
                            is PackDownloadOutcome.AlreadyDownloading,
                            is PackDownloadOutcome.PromptRequired,
                            -> Unit
                        }
                    },
                )
            }
        }

        if (isCloudConfigured) {
            WordwaySecondaryButton(
                text = "Dùng ngay bằng AI đám mây",
                compact = true,
                modifier = Modifier.fillMaxWidth(),
                onClick = {
                    CloudConsentGate.requestCloudProcessing(core = core, onError = onShowError)
                },
            )
        }

        WordwayGhostButton(
            text = "Quản lý gói AI trong Cài đặt",
            onClick = onOpenSettings,
        )
    }
}

@Composable
private fun CameraLanguageFlagChip(
    language: TargetLanguage,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(999.dp)
    val bg = if (selected) WordwayColors.SurfaceWarmActive else WordwayColors.SurfaceElevated
    val fg = if (selected) WordwayColors.ActionOrangeInk else WordwayColors.InkSecondary
    val border = if (selected) WordwayColors.ActionOrangeInk.copy(alpha = 0.45f) else WordwayColors.BorderCrisp
    Row(
        modifier =
            Modifier
                .heightIn(min = 42.dp)
                .clip(shape)
                .background(bg)
                .border(1.5.dp, border, shape)
                .clickable(onClick = onClick)
                .padding(horizontal = 12.dp, vertical = 7.dp),
        horizontalArrangement = Arrangement.spacedBy(7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        WordwayLanguageFlagIcon(
            language = language,
            modifier = Modifier.size(width = 22.dp, height = 15.dp),
        )
        WordwayText(
            text = WordwayDisplayLabels.targetLanguageNameVi(language),
            style = WordwayDesign.typography.labelChip,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
            color = fg,
            maxLines = 1,
        )
    }
}

@Composable
private fun MandatorySpeechPacksCameraCard(
    core: WordwayCore,
    modelPacksState: ModelPacksUiState,
    selectedLanguage: TargetLanguage,
    onOpenSettings: () -> Unit,
    onShowError: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    ModelPackPromptDialog(
        prompt = modelPacksState.activePrompt,
        onResolve = { choice -> core.modelPacks.resolvePrompt(choice) },
    )

    val ttsReady = AndroidModelReadinessPolicy.isTtsReady(modelPacksState)
    val asrReady = AndroidModelReadinessPolicy.isAnyAsrReady(modelPacksState)
    val requiredIds =
        remember(selectedLanguage, ttsReady, asrReady, modelPacksState.speechPackItems) {
            val baseIds = core.modelPacks.onboardingSpeechPackIds(selectedLanguage)
            val missing = mutableListOf<ModelPackItemUi>()
            if (!ttsReady) {
                val ttsCandidates =
                    modelPacksState.speechPackItems.filter { it.descriptor.packRole == ModelPackRole.SPEECH_TTS }
                val picked =
                    ttsCandidates.firstOrNull { it.descriptor.id in baseIds } ?: ttsCandidates.firstOrNull()
                if (picked != null) {
                    missing.add(picked)
                }
            }
            if (!asrReady) {
                val asrCandidates =
                    modelPacksState.speechPackItems.filter { it.descriptor.packRole == ModelPackRole.SPEECH_ASR }
                val picked =
                    asrCandidates.firstOrNull { it.descriptor.id in baseIds } ?: asrCandidates.firstOrNull()
                if (picked != null) {
                    missing.add(picked)
                }
            }
            missing
        }
    val notStartedIds =
        requiredIds
            .filter {
                it.stage is PackStage.NotDownloaded || it.stage is PackStage.Paused || it.stage is PackStage.Failed
            }.map { it.descriptor.id }

    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(24.dp))
                .background(WordwayColors.SurfaceElevated.copy(alpha = 0.96f))
                .border(2.dp, WordwayColors.BorderCrisp, RoundedCornerShape(24.dp))
                .padding(horizontal = 18.dp, vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        WordwayMascotView(
            pose = WordwayMascotPose.CAMERA,
            height = 70.dp,
            animated = true,
            showShadow = false,
        )
        WordwayText(
            text = "Hoàn tất tải gói giọng nói",
            style = WordwayDesign.typography.titleMedium,
            color = WordwayColors.InkPrimary,
            textAlign = TextAlign.Center,
        )
        WordwayText(
            text = "Cần tải đủ Giọng đọc (TTS) và Nhận diện giọng nói (ASR) trước khi sử dụng.",
            style = WordwayDesign.typography.bodySmall,
            color = WordwayColors.InkSecondary,
            textAlign = TextAlign.Center,
        )

        requiredIds.forEach { packItem ->
            val sizeLabel = WordwayDisplayLabels.formatBytesVi(packItem.descriptor.sizeBytes)
            val title = WordwayDisplayLabels.offlinePackFriendlyTitleVi(packItem.descriptor.id)
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(WordwayColors.CanvasCream)
                        .border(1.dp, WordwayColors.BorderCrisp, RoundedCornerShape(14.dp))
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                        WordwayText(
                            text = title,
                            style = WordwayDesign.typography.titleSmall,
                            color = WordwayColors.InkPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        WordwayText(
                            text = sizeLabel,
                            style = WordwayDesign.typography.labelNav.copy(fontFeatureSettings = "tnum"),
                            color = WordwayColors.InkSecondary,
                        )
                    }
                    when (packItem.stage) {
                        is PackStage.Downloading,
                        is PackStage.Verifying,
                        -> {
                            WordwayTonalChip(
                                text = "${packItem.percent}%",
                                selected = true,
                                onClick = { core.modelPacks.pauseDownload(packItem.descriptor.id) },
                            )
                        }
                        is PackStage.Installed -> {
                            WordwayIcon(
                                glyph = WordwayIconGlyph.CHECK,
                                tint = WordwayColors.PamGoodInk,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                        else -> {
                            Box(
                                modifier =
                                    Modifier
                                        .size(36.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(WordwayColors.HeroPeachBg)
                                        .border(1.2.dp, WordwayColors.ActionOrangePrimary, RoundedCornerShape(10.dp))
                                        .clickable {
                                            when (val res = core.modelPacks.downloadPack(packItem.descriptor.id)) {
                                                is PackDownloadOutcome.Failed -> onShowError(res.messageVi)
                                                else -> Unit
                                            }
                                        },
                                contentAlignment = Alignment.Center,
                            ) {
                                WordwayIcon(
                                    glyph = WordwayIconGlyph.DOWNLOAD,
                                    tint = WordwayColors.ActionOrangePrimary,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    }
                }
                when (val stage = packItem.stage) {
                    is PackStage.Downloading -> {
                        WordwayProgressBar(
                            progress = packItem.progressFraction,
                            fillColor = WordwayColors.BrandTangerine,
                        )
                        val tail =
                            WordwayUiTextFormatters.formatPackDownloadStatusVi(
                                statusDetailVi = stage.statusDetailVi ?: packItem.statusDetailVi,
                                speedBytesPerSec = stage.speedBytesPerSec,
                                etaSeconds = stage.etaSeconds,
                            )
                        WordwayText(
                            text = tail,
                            style = WordwayDesign.typography.labelNav.copy(fontFeatureSettings = "tnum"),
                            color = WordwayColors.ActionOrangeInk,
                        )
                    }
                    is PackStage.Verifying -> {
                        WordwayProgressBar(
                            progress = 1f,
                            fillColor = WordwayColors.ActionGreenPrimary,
                        )
                    }
                    else -> Unit
                }
            }
        }

        if (notStartedIds.isNotEmpty()) {
            WordwayPrimaryButton(
                text = "Tải ngay các gói còn thiếu",
                icon = WordwayIconGlyph.DOWNLOAD,
                tone = WordwayButtonTone.TANGERINE,
                compact = true,
                modifier = Modifier.fillMaxWidth(),
                onClick = {
                    for (packId in notStartedIds) {
                        when (val res = core.modelPacks.downloadPack(packId)) {
                            is PackDownloadOutcome.Failed -> {
                                onShowError(res.messageVi)
                                break
                            }
                            is PackDownloadOutcome.PromptRequired -> break
                            else -> Unit
                        }
                    }
                },
            )
        }

        WordwayGhostButton(
            text = "Quản lý gói AI trong Cài đặt",
            onClick = onOpenSettings,
        )
    }
}

@Composable
private fun CameraPermissionPromptCard(
    cameraAvailability: CameraAvailabilityState,
    onRequestCameraPermission: () -> Unit,
    onPickGalleryPhoto: () -> Unit,
) {
    val needsPermission =
        cameraAvailability == CameraAvailabilityState.PERMISSION_REQUIRED ||
            cameraAvailability == CameraAvailabilityState.PERMISSION_DENIED
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(24.dp))
                .background(WordwayColors.CameraGlass)
                .border(1.2.dp, WordwayColors.CameraGlassStroke, RoundedCornerShape(24.dp))
                .padding(horizontal = 20.dp, vertical = 18.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        WordwayMascotView(
            pose = WordwayMascotPose.CAMERA,
            height = 76.dp,
            animated = true,
            showShadow = false,
        )
        WordwayText(
            text =
                if (needsPermission) {
                    "Cấp quyền camera để chỉ vật và học từ trực tiếp"
                } else {
                    "Chọn ảnh từ thư viện hoặc dùng câu hỏi bằng chữ"
                },
            style = WordwayDesign.typography.titleMedium,
            color = WordwayColors.InkOnDark,
            textAlign = TextAlign.Center,
        )
        if (needsPermission) {
            WordwayPrimaryButton(
                text = "Cấp quyền Camera",
                icon = WordwayIconGlyph.CAMERA,
                tone = WordwayButtonTone.TANGERINE,
                compact = true,
                onClick = onRequestCameraPermission,
                modifier = Modifier.fillMaxWidth(),
            )
            WordwayGhostButton(
                text = "Chọn ảnh từ thư viện",
                icon = WordwayIconGlyph.PHOTO,
                onClick = onPickGalleryPhoto,
            )
        } else {
            WordwaySecondaryButton(
                text = "Chọn ảnh từ thư viện",
                icon = WordwayIconGlyph.PHOTO,
                compact = true,
                onClick = onPickGalleryPhoto,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun rememberDecodedPhotoBitmap(photoUri: String?): androidx.compose.runtime.State<ImageBitmap?> {
    val context = LocalContext.current
    return produceState<ImageBitmap?>(initialValue = null, key1 = photoUri) {
        val trimmed = photoUri?.trim()
        if (trimmed.isNullOrEmpty() || trimmed.startsWith("demo://", ignoreCase = true)) {
            value = null
            return@produceState
        }
        value =
            withContext(Dispatchers.IO) {
                runCatching {
                    AndroidBitmapLoader
                        .decodeDownsampledUpright(
                            context = context,
                            sourceUriString = trimmed,
                            maxLongEdgePx = AndroidPhotoCompressor.DEFAULT_MAX_LONG_EDGE_PX,
                        )?.asImageBitmap()
                }.getOrNull()
            }
    }
}
