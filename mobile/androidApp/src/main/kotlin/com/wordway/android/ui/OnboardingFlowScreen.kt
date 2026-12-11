package com.wordway.android.ui

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wordway.android.platform.AndroidCameraController
import com.wordway.android.platform.AndroidSpeechRecognizerAdapter
import com.wordway.android.platform.WordwayAndroidHaptics
import com.wordway.shared.core.Learner
import com.wordway.shared.core.LearnerMutationOutcome
import com.wordway.shared.core.LearnerSlice
import com.wordway.shared.core.Level
import com.wordway.shared.core.OnboardingCompletionOutcome
import com.wordway.shared.core.Persona
import com.wordway.shared.core.ProcessingMode
import com.wordway.shared.core.TargetLanguage
import com.wordway.shared.core.WordwayCore
import com.wordway.shared.core.WordwayDisplayLabels
import com.wordway.shared.core.WordwayUiTextFormatters
import com.wordway.shared.core.packs.ModelPackItemUi
import com.wordway.shared.core.packs.ModelPackRole
import com.wordway.shared.core.packs.ModelPacksUiState
import com.wordway.shared.core.packs.PackDownloadOutcome
import com.wordway.shared.core.packs.PackStage
import com.wordway.shared.core.speech.SoundCue
import kotlinx.coroutines.launch

enum class OnboardingStep {
    WELCOME,
    LANGUAGE,
    PERSONA,
    PERMISSIONS,
    AI_SETUP,
    ACCOUNT_CHOICE,
}

data class OnboardingSpeechRequirementStatus(
    val hasInstalledTts: Boolean,
    val hasInstalledAsr: Boolean,
    val isDownloadingTts: Boolean,
    val isDownloadingAsr: Boolean,
    val recommendedTtsToDownloadId: String? = null,
    val recommendedAsrToDownloadId: String? = null,
) {
    val isSatisfied: Boolean
        get() = hasInstalledTts && hasInstalledAsr

    val hasStartedOrInstalled: Boolean
        get() = (hasInstalledTts || isDownloadingTts) && (hasInstalledAsr || isDownloadingAsr)

    val pendingDownloadPackIds: List<String>
        get() = listOfNotNull(recommendedTtsToDownloadId, recommendedAsrToDownloadId)

    val missingSummaryVi: String
        get() =
            when {
                isSatisfied -> ""
                hasStartedOrInstalled ->
                    "Đang tải nền gói TTS và ASR. Cần tải xong mới dùng được tính năng."
                !hasInstalledTts && !hasInstalledAsr ->
                    "Gói TTS & ASR sẽ tải nền khi vào app, và cần tải đủ mới dùng được."
                !hasInstalledTts ->
                    if (isDownloadingTts) {
                        "Đang tải nền gói Giọng đọc (TTS)."
                    } else {
                        "Cần tải gói Giọng đọc (TTS) để phát âm."
                    }
                else ->
                    if (isDownloadingAsr) {
                        "Đang tải nền gói Nhận diện giọng nói (ASR)."
                    } else {
                        "Cần tải gói Nhận diện giọng nói (ASR) để dùng micro."
                    }
            }
}

data class OnboardingDraftState(
    val currentStep: OnboardingStep = OnboardingStep.WELCOME,
    val selectedLanguage: TargetLanguage = TargetLanguage.EN,
    val selectedPersona: Persona = Persona.BUDDY,
    val cameraPermissionGranted: Boolean = false,
    val micPermissionGranted: Boolean = false,
    val permissionsSkipped: Boolean = false,
    val enableMoments: Boolean = true,
    val showPreOnboardingAuth: Boolean = false,
    val errorMessageVi: String? = null,
) {
    val activeSteps: List<OnboardingStep>
        get() =
            if (enableMoments) {
                OnboardingStep.entries
            } else {
                OnboardingStep.entries.filter { it != OnboardingStep.ACCOUNT_CHOICE }
            }

    val stepNumber: Int
        get() = activeSteps.indexOf(currentStep).coerceAtLeast(0) + 1

    val totalSteps: Int
        get() = activeSteps.size

    val progressFraction: Float
        get() = stepNumber.toFloat() / totalSteps.toFloat()

    val canGoBack: Boolean
        get() = currentStep != OnboardingStep.WELCOME

    val isFinalStep: Boolean
        get() = currentStep == activeSteps.last()
}

object OnboardingFlowReducer {
    fun nextStep(state: OnboardingDraftState): OnboardingDraftState {
        val entries = state.activeSteps
        val nextIndex = (entries.indexOf(state.currentStep) + 1).coerceAtMost(entries.lastIndex)
        return state.copy(currentStep = entries[nextIndex], errorMessageVi = null)
    }

    fun previousStep(state: OnboardingDraftState): OnboardingDraftState {
        val entries = state.activeSteps
        val prevIndex = (entries.indexOf(state.currentStep) - 1).coerceAtLeast(0)
        return state.copy(currentStep = entries[prevIndex], errorMessageVi = null)
    }

    fun selectLanguage(
        state: OnboardingDraftState,
        language: TargetLanguage,
    ): OnboardingDraftState = state.copy(selectedLanguage = language, errorMessageVi = null)

    fun selectPersona(
        state: OnboardingDraftState,
        persona: Persona,
    ): OnboardingDraftState = state.copy(selectedPersona = persona, errorMessageVi = null)

    fun updatePermissions(
        state: OnboardingDraftState,
        cameraGranted: Boolean,
        micGranted: Boolean,
    ): OnboardingDraftState =
        state.copy(
            cameraPermissionGranted = cameraGranted,
            micPermissionGranted = micGranted,
            errorMessageVi = null,
        )

    fun skipPermissions(state: OnboardingDraftState): OnboardingDraftState =
        state.copy(
            permissionsSkipped = true,
            currentStep = OnboardingStep.AI_SETUP,
            errorMessageVi = null,
        )

    /**
     * Opens full-screen pre-onboarding Moments Auth overlay WITHOUT completing Onboarding
     * so tapping Back returns to the exact active step with all selections preserved (ADR-0012).
     */
    fun openPreOnboardingAuth(state: OnboardingDraftState): OnboardingDraftState {
        if (!state.enableMoments) return state
        return state.copy(showPreOnboardingAuth = true, errorMessageVi = null)
    }

    /**
     * Dismisses pre-onboarding Moments Auth overlay and restores the exact Onboarding step & draft.
     */
    fun dismissPreOnboardingAuth(state: OnboardingDraftState): OnboardingDraftState =
        state.copy(showPreOnboardingAuth = false, errorMessageVi = null)

    fun complete(
        core: WordwayCore,
        draft: OnboardingDraftState,
    ): OnboardingCompletionOutcome {
        val outcome =
            core.learner.completeOnboarding(
                targetLanguage = draft.selectedLanguage,
                level = Level.A1,
                persona = draft.selectedPersona,
                dailyGoalMinutes = Learner.DEFAULT_DAILY_GOAL_MINUTES,
            )
        if (outcome is OnboardingCompletionOutcome.Completed) {
            core.setBackgroundMusicActive(false)
            core.playSoundEffect(SoundCue.LESSON_FANFARE)
        }
        return outcome
    }

    /**
     * Commits Onboarding ONLY after pre-onboarding Moments authentication has actually succeeded.
     */
    fun completeAfterPreOnboardingAuth(
        core: WordwayCore,
        draft: OnboardingDraftState,
    ): OnboardingCompletionOutcome = complete(core = core, draft = draft.copy(showPreOnboardingAuth = false))

    fun evaluateSpeechRequirement(
        ttsItems: List<ModelPackItemUi>,
        asrItems: List<ModelPackItemUi>,
    ): OnboardingSpeechRequirementStatus {
        val actionableTts = ttsItems.filter { it.stage !is PackStage.MirrorUnavailable }
        val actionableAsr = asrItems.filter { it.stage !is PackStage.MirrorUnavailable }

        val hasInstalledTts = actionableTts.isEmpty() || actionableTts.any { it.stage is PackStage.Installed }
        val hasInstalledAsr = actionableAsr.isEmpty() || actionableAsr.any { it.stage is PackStage.Installed }

        val isDownloadingTts =
            actionableTts.any { it.stage is PackStage.Downloading || it.stage is PackStage.Verifying }
        val isDownloadingAsr =
            actionableAsr.any { it.stage is PackStage.Downloading || it.stage is PackStage.Verifying }

        val recommendedTtsId =
            if (!hasInstalledTts && !isDownloadingTts) {
                actionableTts.firstOrNull()?.descriptor?.id
            } else {
                null
            }
        val recommendedAsrId =
            if (!hasInstalledAsr && !isDownloadingAsr) {
                actionableAsr.firstOrNull()?.descriptor?.id
            } else {
                null
            }

        return OnboardingSpeechRequirementStatus(
            hasInstalledTts = hasInstalledTts,
            hasInstalledAsr = hasInstalledAsr,
            isDownloadingTts = isDownloadingTts,
            isDownloadingAsr = isDownloadingAsr,
            recommendedTtsToDownloadId = recommendedTtsId,
            recommendedAsrToDownloadId = recommendedAsrId,
        )
    }
}

private fun resolveOnboardingSpeechCategories(
    core: WordwayCore,
    selectedLanguage: TargetLanguage,
    modelPacksState: ModelPacksUiState,
): Pair<List<ModelPackItemUi>, List<ModelPackItemUi>> {
    val onboardingSpeechIds = core.modelPacks.onboardingSpeechPackIds(selectedLanguage)
    val byId = modelPacksState.speechPackItems.associateBy { it.descriptor.id }
    val onboardingSpeechItems = onboardingSpeechIds.mapNotNull { byId[it] }
    val optionalAsrPackId = core.modelPacks.optionalOnboardingAsrPackId(selectedLanguage)
    val optionalAsrItem =
        if (optionalAsrPackId == null || optionalAsrPackId in onboardingSpeechIds) {
            null
        } else {
            modelPacksState.speechPackItems.firstOrNull { it.descriptor.id == optionalAsrPackId }
        }

    val pickedTts = onboardingSpeechItems.filter { it.descriptor.packRole == ModelPackRole.SPEECH_TTS }
    val ttsItems =
        if (pickedTts.isNotEmpty()) {
            pickedTts
        } else {
            modelPacksState.speechPackItems.filter { it.descriptor.packRole == ModelPackRole.SPEECH_TTS }
        }

    val baseAsr = onboardingSpeechItems.filter { it.descriptor.packRole == ModelPackRole.SPEECH_ASR }
    val mergedAsr =
        if (optionalAsrItem != null && baseAsr.none { it.descriptor.id == optionalAsrItem.descriptor.id }) {
            baseAsr + optionalAsrItem
        } else {
            baseAsr
        }
    val asrItems =
        if (mergedAsr.isNotEmpty()) {
            mergedAsr
        } else {
            modelPacksState.speechPackItems.filter { it.descriptor.packRole == ModelPackRole.SPEECH_ASR }
        }
    return ttsItems to asrItems
}

@Composable
fun OnboardingFlowScreen(
    core: WordwayCore,
    cameraController: AndroidCameraController,
    speechRecognizer: AndroidSpeechRecognizerAdapter,
    isCloudConfigured: Boolean,
    enableMoments: Boolean = true,
    draft: OnboardingDraftState,
    onDraftChange: (OnboardingDraftState) -> Unit,
    shouldPlayWelcomeAudio: Boolean = true,
    onWelcomeAudioPlayed: () -> Unit = {},
    onCompleted: () -> Unit = {},
    onOpenPreOnboardingAuth: () -> Unit = {},
) {
    val view = LocalView.current
    val learnerState by core.learner.state.collectAsState()
    val modelPacksState by core.modelPacks.state.collectAsState()
    val hapticsEnabled = learnerState.learner.hapticsEnabled

    val cameraPermissionLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            onDraftChange(
                OnboardingFlowReducer.updatePermissions(
                    state = draft,
                    cameraGranted = granted || cameraController.hasCameraPermission(),
                    micGranted = draft.micPermissionGranted || speechRecognizer.hasRecordAudioPermission(),
                ),
            )
            if (granted) {
                core.playSoundEffect(SoundCue.CORRECT_STEP_1)
                WordwayAndroidHaptics.performSuccess(view, hapticsEnabled)
            }
        }

    val micPermissionLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            speechRecognizer.refreshAvailability()
            onDraftChange(
                OnboardingFlowReducer.updatePermissions(
                    state = draft,
                    cameraGranted = draft.cameraPermissionGranted || cameraController.hasCameraPermission(),
                    micGranted = granted || speechRecognizer.hasRecordAudioPermission(),
                ),
            )
            if (granted) {
                core.playSoundEffect(SoundCue.CORRECT_STEP_1)
                WordwayAndroidHaptics.performSuccess(view, hapticsEnabled)
            }
        }

    LaunchedEffect(shouldPlayWelcomeAudio) {
        if (shouldPlayWelcomeAudio) {
            core.playSoundEffect(SoundCue.ONBOARDING_WELCOME)
            onWelcomeAudioPlayed()
        }
        core.setBackgroundMusicActive(true)
    }

    DisposableEffect(Unit) {
        onDispose {
            core.setBackgroundMusicActive(false)
        }
    }

    fun playSelectionFeedback() {
        core.playSoundEffect(SoundCue.TAP)
        WordwayAndroidHaptics.performTap(view, hapticsEnabled)
    }

    val toast = LocalWordwayToast.current
    LaunchedEffect(draft.errorMessageVi) {
        val err = draft.errorMessageVi ?: return@LaunchedEffect
        toast.show(err, WordwayToastKind.ERROR)
        onDraftChange(draft.copy(errorMessageVi = null))
    }

    fun finishOnboardingOffline() {
        when (val outcome = OnboardingFlowReducer.complete(core = core, draft = draft)) {
            is OnboardingCompletionOutcome.Completed -> {
                WordwayAndroidHaptics.performSuccess(view, hapticsEnabled)
                onCompleted()
            }
            is OnboardingCompletionOutcome.Failed -> {
                WordwayAndroidHaptics.performError(view, hapticsEnabled)
                onDraftChange(draft.copy(errorMessageVi = outcome.messageVi))
            }
        }
    }

    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .background(WordwayColors.CanvasCream),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Top bar: Back + glossy 3D Duolingo-style progress bar
            if (draft.currentStep != OnboardingStep.WELCOME) {
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    WordwayIconButton(
                        glyph = WordwayIconGlyph.BACK,
                        onClick = {
                            playSelectionFeedback()
                            onDraftChange(OnboardingFlowReducer.previousStep(draft))
                        },
                        size = 44.dp,
                        cornerRadius = 14.dp,
                        contentDescription = "Quay lại bước trước",
                    )
                    WordwayProgressBar(
                        progress = draft.progressFraction,
                        fillColor = WordwayColors.ActionGreenPrimary,
                        height = 14.dp,
                        modifier = Modifier.weight(1f),
                    )
                    WordwayText(
                        text = "${draft.stepNumber}/${draft.totalSteps}",
                        style = WordwayDesign.typography.labelChip.copy(fontFeatureSettings = "tnum"),
                        color = WordwayColors.InkSecondary,
                    )
                }
            } else {
                Spacer(Modifier.height(20.dp))
            }

            // Main step content
            Column(
                modifier =
                    Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 20.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                when (draft.currentStep) {
                    OnboardingStep.WELCOME -> OnboardingWelcomeStep()
                    OnboardingStep.LANGUAGE ->
                        OnboardingLanguageStep(
                            selectedLanguage = draft.selectedLanguage,
                            onSelect = { lang ->
                                playSelectionFeedback()
                                onDraftChange(OnboardingFlowReducer.selectLanguage(draft, lang))
                            },
                        )
                    OnboardingStep.PERSONA ->
                        OnboardingPersonaStep(
                            selectedPersona = draft.selectedPersona,
                            onSelectPersona = { persona ->
                                playSelectionFeedback()
                                onDraftChange(OnboardingFlowReducer.selectPersona(draft, persona))
                            },
                        )
                    OnboardingStep.PERMISSIONS ->
                        OnboardingPermissionsStep(
                            cameraGranted = draft.cameraPermissionGranted,
                            micGranted = draft.micPermissionGranted,
                            onRequestCamera = {
                                playSelectionFeedback()
                                cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
                            },
                            onRequestMic = {
                                playSelectionFeedback()
                                micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                            },
                            onSkip = {
                                playSelectionFeedback()
                                onDraftChange(OnboardingFlowReducer.skipPermissions(draft))
                            },
                        )
                    OnboardingStep.AI_SETUP ->
                        OnboardingAiSetupStep(
                            core = core,
                            selectedLanguage = draft.selectedLanguage,
                            learnerState = learnerState,
                            modelPacksState = modelPacksState,
                            isCloudConfigured = isCloudConfigured,
                            onRequestCloud = {
                                playSelectionFeedback()
                                CloudConsentGate.requestCloudProcessing(
                                    core = core,
                                    onError = { msg -> onDraftChange(draft.copy(errorMessageVi = msg)) },
                                )
                            },
                            onShowError = { msg -> onDraftChange(draft.copy(errorMessageVi = msg)) },
                        )
                    OnboardingStep.ACCOUNT_CHOICE -> OnboardingAccountChoiceStep()
                }
                Spacer(Modifier.height(12.dp))
            }

            // Pinned bottom 3D tactile CTA footer
            if (draft.currentStep == OnboardingStep.ACCOUNT_CHOICE) {
                Column(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .background(WordwayColors.CanvasCream)
                            .padding(horizontal = 20.dp, vertical = 14.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    WordwayPrimaryButton(
                        text = "Chạy ngoại tuyến ngay",
                        icon = WordwayIconGlyph.CAMERA,
                        tone = WordwayButtonTone.SUCCESS,
                        modifier = Modifier.fillMaxWidth(),
                        onClick = { finishOnboardingOffline() },
                    )
                    if (enableMoments) {
                        WordwaySecondaryButton(
                            text = "Đăng nhập hoặc tạo Moments",
                            icon = WordwayIconGlyph.HEART,
                            modifier = Modifier.fillMaxWidth(),
                            onClick = {
                                playSelectionFeedback()
                                onOpenPreOnboardingAuth()
                            },
                        )
                    }
                }
            } else {
                val aiSpeechGate =
                    remember(draft.currentStep, draft.selectedLanguage, modelPacksState.speechPackItems) {
                        if (draft.currentStep != OnboardingStep.AI_SETUP) {
                            null
                        } else {
                            val (ttsItems, asrItems) =
                                resolveOnboardingSpeechCategories(
                                    core = core,
                                    selectedLanguage = draft.selectedLanguage,
                                    modelPacksState = modelPacksState,
                                )
                            OnboardingFlowReducer.evaluateSpeechRequirement(ttsItems, asrItems)
                        }
                    }
                val needsSpeechDownloadStart =
                    aiSpeechGate != null && aiSpeechGate.pendingDownloadPackIds.isNotEmpty()
                val pendingSpeechIds = aiSpeechGate?.pendingDownloadPackIds.orEmpty()

                Column(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .background(WordwayColors.CanvasCream)
                            .padding(horizontal = 20.dp, vertical = 14.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (aiSpeechGate != null && !aiSpeechGate.isSatisfied) {
                        WordwayText(
                            text = aiSpeechGate.missingSummaryVi,
                            style = WordwayDesign.typography.labelNav,
                            color = WordwayColors.InkSecondary,
                            textAlign = TextAlign.Center,
                        )
                    }
                    val primaryText =
                        when {
                            needsSpeechDownloadStart ->
                                if (draft.isFinalStep) "Tải nền & Vào học" else "Tải nền & Tiếp tục"
                            draft.currentStep == OnboardingStep.WELCOME -> "Bắt đầu"
                            draft.currentStep == OnboardingStep.AI_SETUP ->
                                if (draft.isFinalStep) "Bắt đầu học ngay" else "Tiếp tục"
                            else -> "Tiếp tục"
                        }
                    val primaryTone =
                        when {
                            needsSpeechDownloadStart -> WordwayButtonTone.TANGERINE
                            draft.isFinalStep -> WordwayButtonTone.SUCCESS
                            draft.currentStep == OnboardingStep.WELCOME -> WordwayButtonTone.TANGERINE
                            else -> WordwayButtonTone.BURNT_ORANGE
                        }
                    val advanceAfterAiStep: () -> Unit = {
                        if (draft.isFinalStep) {
                            finishOnboardingOffline()
                        } else {
                            onDraftChange(OnboardingFlowReducer.nextStep(draft))
                        }
                    }
                    WordwayPrimaryButton(
                        text = primaryText,
                        icon =
                            when {
                                needsSpeechDownloadStart -> WordwayIconGlyph.DOWNLOAD
                                draft.isFinalStep -> WordwayIconGlyph.CHECK
                                else -> WordwayIconGlyph.FORWARD
                            },
                        tone = primaryTone,
                        enabled = true,
                        modifier = Modifier.fillMaxWidth(),
                        onClick = {
                            if (needsSpeechDownloadStart) {
                                playSelectionFeedback()
                                var waitingForPromptOrError = false
                                for (packId in pendingSpeechIds) {
                                    when (val res = core.modelPacks.downloadPack(packId)) {
                                        is PackDownloadOutcome.Failed -> {
                                            waitingForPromptOrError = true
                                            onDraftChange(draft.copy(errorMessageVi = res.messageVi))
                                            break
                                        }
                                        is PackDownloadOutcome.PromptRequired -> {
                                            waitingForPromptOrError = true
                                            break
                                        }
                                        is PackDownloadOutcome.Started,
                                        is PackDownloadOutcome.AlreadyInstalled,
                                        is PackDownloadOutcome.AlreadyDownloading,
                                        -> Unit
                                    }
                                }
                                if (!waitingForPromptOrError) {
                                    advanceAfterAiStep()
                                }
                            } else if (draft.isFinalStep) {
                                finishOnboardingOffline()
                            } else {
                                playSelectionFeedback()
                                onDraftChange(OnboardingFlowReducer.nextStep(draft))
                            }
                        },
                    )
                    if (draft.currentStep == OnboardingStep.AI_SETUP &&
                        aiSpeechGate != null &&
                        !aiSpeechGate.isSatisfied &&
                        needsSpeechDownloadStart
                    ) {
                        WordwayGhostButton(
                            text = "Tải sau trong Cài đặt",
                            onClick = {
                                playSelectionFeedback()
                                advanceAfterAiStep()
                            },
                        )
                    }
                    if (draft.currentStep == OnboardingStep.WELCOME && enableMoments) {
                        WordwayGhostButton(
                            text = "Đã có tài khoản? Đăng nhập",
                            onClick = {
                                playSelectionFeedback()
                                onOpenPreOnboardingAuth()
                            },
                        )
                    }
                }
            }
        }
    }

    ModelPackPromptDialog(
        prompt = modelPacksState.activePrompt,
        onResolve = { choice -> core.modelPacks.resolvePrompt(choice) },
    )
}

@Composable
private fun OnboardingWelcomeStep() {
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(top = 36.dp, bottom = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        WordwayWordmark(
            fontSize = 30.sp,
            showOrangeEmblem = true,
            showRays = false,
        )
        Spacer(Modifier.height(6.dp))
        PointedSpeechBubble(
            text = "Chào bạn! Mình là Bé Cam. Học ngoại ngữ ngay từ đồ vật quanh bạn nhé!",
            tailPosition = SpeechBubbleTailPosition.BOTTOM,
            modifier = Modifier.fillMaxWidth(),
        )
        WordwayMascotView(
            pose = WordwayMascotPose.CELEBRATE,
            height = 184.dp,
            animated = true,
            showShadow = true,
            showSparkles = false,
        )
    }
}

@Composable
private fun OnboardingLanguageStep(
    selectedLanguage: TargetLanguage,
    onSelect: (TargetLanguage) -> Unit,
) {
    OnboardingMascotSpeechRow(
        pose = WordwayMascotPose.EXPLORE,
        messageVi = "Bạn muốn học ngôn ngữ nào cùng Bé Cam?",
    )
    WordwayText(
        text = "Dành cho người nói Tiếng Việt",
        style = WordwayDesign.typography.labelChip,
        color = WordwayColors.InkSecondary,
    )
    WordwayDisplayLabels.supportedV1TargetLanguages.forEach { lang ->
        val selected = lang == selectedLanguage
        OnboardingSelectableTile(
            selected = selected,
            onClick = { onSelect(lang) },
        ) {
            WordwayLanguageFlagIcon(
                language = lang,
                modifier = Modifier.size(width = 34.dp, height = 24.dp),
            )
            WordwayText(
                text = WordwayDisplayLabels.targetLanguageNameVi(lang),
                style = WordwayDesign.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = WordwayColors.InkPrimary,
                modifier = Modifier.weight(1f),
            )
            if (selected) {
                WordwayIcon(
                    glyph = WordwayIconGlyph.CHECK,
                    tint = WordwayColors.ActionOrangePrimary,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

@Composable
private fun OnboardingPersonaStep(
    selectedPersona: Persona,
    onSelectPersona: (Persona) -> Unit,
) {
    OnboardingMascotSpeechRow(
        pose = WordwayMascotPose.FRIENDS,
        messageVi = "Bạn thích gia sư Bé Cam trò chuyện theo phong cách nào?",
    )

    Persona.entries.forEach { persona ->
        val selected = persona == selectedPersona
        val glyph =
            when (persona) {
                Persona.BUDDY -> WordwayIconGlyph.HEART
                Persona.COACH -> WordwayIconGlyph.LIBRARY
                Persona.TRAVELER -> WordwayIconGlyph.FLAG
            }
        OnboardingSelectableTile(
            selected = selected,
            onClick = { onSelectPersona(persona) },
        ) {
            Box(
                modifier =
                    Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(if (selected) WordwayColors.ActionOrangePrimary else WordwayColors.SurfaceTonal),
                contentAlignment = Alignment.Center,
            ) {
                WordwayIcon(
                    glyph = glyph,
                    tint = if (selected) WordwayColors.InkOnDark else WordwayColors.ActionOrangeInk,
                    modifier = Modifier.size(20.dp),
                )
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                WordwayText(
                    text = persona.displayNameVi,
                    style = WordwayDesign.typography.titleMedium,
                    color = if (selected) WordwayColors.ActionOrangePrimary else WordwayColors.InkPrimary,
                )
                WordwayText(
                    text = persona.descriptionVi,
                    style = WordwayDesign.typography.bodySmall,
                    color = WordwayColors.InkSecondary,
                )
            }
            if (selected) {
                WordwayIcon(
                    glyph = WordwayIconGlyph.CHECK,
                    tint = WordwayColors.ActionOrangePrimary,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
private fun OnboardingAccountChoiceStep() {
    Column(
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        WordwayMascotView(
            pose = WordwayMascotPose.CELEBRATE,
            height = 160.dp,
            animated = true,
            showShadow = true,
            showSparkles = false,
        )
        WordwayText(
            text = "Mọi thứ đã sẵn sàng!",
            style = WordwayDesign.typography.headlineLarge,
            color = WordwayColors.InkPrimary,
            textAlign = TextAlign.Center,
        )
        WordwayText(
            text = "Học ngay trên máy hoặc kết nối Moments cùng bạn bè.",
            style = WordwayDesign.typography.bodyMedium,
            color = WordwayColors.InkSecondary,
            textAlign = TextAlign.Center,
        )
    }

    WordwayCard(
        cornerRadius = 20.dp,
        containerColor = WordwayColors.SurfaceElevated,
        borderColor = WordwayColors.BorderCrisp,
        contentPadding = PaddingValues(16.dp),
        showBottomLip = false,
    ) {
        OnboardingFinishHighlightRow(
            icon = WordwayIconGlyph.CAMERA,
            iconTint = WordwayColors.ActionGreenPrimary,
            iconBg = WordwayColors.HeroMintBg,
            title = "Học ngoại tuyến ngay trên máy",
            subtitle = "Chụp ảnh, tạo thẻ và ôn tập không cần tài khoản.",
        )
        WordwayDivider()
        OnboardingFinishHighlightRow(
            icon = WordwayIconGlyph.HEART,
            iconTint = WordwayColors.ActionOrangePrimary,
            iconBg = WordwayColors.HeroPeachBg,
            title = "Kết nối Moments với bạn bè",
            subtitle = "Chia sẻ thẻ mới, tạo vòng bạn thân và giữ lửa cùng nhau.",
        )
    }
}

@Composable
private fun OnboardingFinishHighlightRow(
    icon: WordwayIconGlyph,
    iconTint: Color,
    iconBg: Color,
    title: String,
    subtitle: String,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier =
                Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(iconBg),
            contentAlignment = Alignment.Center,
        ) {
            WordwayIcon(
                glyph = icon,
                tint = iconTint,
                modifier = Modifier.size(20.dp),
            )
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            WordwayText(
                text = title,
                style = WordwayDesign.typography.titleSmall,
                color = WordwayColors.InkPrimary,
            )
            WordwayText(
                text = subtitle,
                style = WordwayDesign.typography.bodySmall,
                color = WordwayColors.InkSecondary,
            )
        }
    }
}

@Composable
private fun OnboardingPermissionsStep(
    cameraGranted: Boolean,
    micGranted: Boolean,
    onRequestCamera: () -> Unit,
    onRequestMic: () -> Unit,
    onSkip: () -> Unit,
) {
    OnboardingMascotSpeechRow(
        pose = WordwayMascotPose.CAMERA,
        messageVi = "Cho phép Camera và Micro để Bé Cam nhìn và nghe cùng bạn nhé!",
    )

    WordwayCard(
        cornerRadius = 20.dp,
        containerColor = WordwayColors.SurfaceElevated,
        borderColor = WordwayColors.BorderCrisp,
        contentPadding = PaddingValues(16.dp),
        showBottomLip = false,
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier =
                    Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(WordwayColors.HeroPeachBg),
                contentAlignment = Alignment.Center,
            ) {
                WordwayIcon(
                    glyph = WordwayIconGlyph.CAMERA,
                    tint = WordwayColors.ActionOrangePrimary,
                    modifier = Modifier.size(22.dp),
                )
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                WordwayText(
                    text = "Camera để học từ vật thật",
                    style = WordwayDesign.typography.titleSmall,
                )
                WordwayText(
                    text = "Chụp đồ vật quanh bạn ngay trên máy.",
                    style = WordwayDesign.typography.bodySmall,
                    color = WordwayColors.InkSecondary,
                )
            }
        }
        OnboardingPermissionActionButton(
            granted = cameraGranted,
            grantLabel = "Cấp quyền Camera",
            grantedLabel = "Đã cấp quyền Camera",
            icon = WordwayIconGlyph.CAMERA,
            onClick = onRequestCamera,
        )

        WordwayDivider()

        Row(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier =
                    Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(WordwayColors.HeroMintBg),
                contentAlignment = Alignment.Center,
            ) {
                WordwayIcon(
                    glyph = WordwayIconGlyph.MIC,
                    tint = WordwayColors.ActionGreenPrimary,
                    modifier = Modifier.size(22.dp),
                )
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                WordwayText(
                    text = "Micro để hỏi & luyện phát âm",
                    style = WordwayDesign.typography.titleSmall,
                )
                WordwayText(
                    text = "Hỏi bằng giọng nói và luyện phát âm.",
                    style = WordwayDesign.typography.bodySmall,
                    color = WordwayColors.InkSecondary,
                )
            }
        }
        OnboardingPermissionActionButton(
            granted = micGranted,
            grantLabel = "Cấp quyền Micro",
            grantedLabel = "Đã cấp quyền Micro",
            icon = WordwayIconGlyph.MIC,
            onClick = onRequestMic,
        )
    }

    Box(
        modifier = Modifier.fillMaxWidth(),
        contentAlignment = Alignment.Center,
    ) {
        WordwayGhostButton(
            text = "Để sau",
            onClick = onSkip,
        )
    }
}

@Composable
private fun OnboardingPermissionActionButton(
    granted: Boolean,
    grantLabel: String,
    grantedLabel: String,
    icon: WordwayIconGlyph,
    onClick: () -> Unit,
) {
    if (granted) {
        val shape = RoundedCornerShape(14.dp)
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 46.dp)
                    .clip(shape)
                    .background(WordwayColors.HeroMintBg)
                    .border(1.5.dp, WordwayColors.ActionGreenPrimary, shape)
                    .padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            WordwayIcon(
                glyph = WordwayIconGlyph.CHECK,
                tint = WordwayColors.PamGoodInk,
                modifier = Modifier.size(16.dp),
                strokeWidth = 2.6.dp,
            )
            WordwayText(
                text = grantedLabel,
                style = WordwayDesign.typography.labelButton,
                color = WordwayColors.PamGoodInk,
            )
        }
    } else {
        WordwaySecondaryButton(
            text = grantLabel,
            icon = icon,
            compact = true,
            modifier = Modifier.fillMaxWidth(),
            onClick = onClick,
        )
    }
}

@Composable
private fun OnboardingAiSetupStep(
    core: WordwayCore,
    selectedLanguage: TargetLanguage,
    learnerState: LearnerSlice,
    modelPacksState: ModelPacksUiState,
    isCloudConfigured: Boolean,
    onRequestCloud: () -> Unit,
    onShowError: (String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var showProcessingSheet by remember { mutableStateOf(false) }

    OnboardingMascotSpeechRow(
        pose = WordwayMascotPose.CELEBRATE,
        messageVi = "Chọn chế độ AI và tải gói cần dùng. Tải xong mới dùng được tính năng.",
    )

    val recommendedPackId = learnerState.recommendedOfflinePackId
    val orderedCoreItems =
        remember(modelPacksState.visibleV1Items, recommendedPackId) {
            val recommended = modelPacksState.visibleV1Items.filter { it.descriptor.id == recommendedPackId }
            val others = modelPacksState.visibleV1Items.filter { it.descriptor.id != recommendedPackId }
            recommended + others
        }
    val (recommendedTtsItems, recommendedAsrItems) =
        remember(selectedLanguage, modelPacksState.speechPackItems) {
            resolveOnboardingSpeechCategories(
                core = core,
                selectedLanguage = selectedLanguage,
                modelPacksState = modelPacksState,
            )
        }
    val allTtsItems =
        remember(modelPacksState.speechPackItems, recommendedTtsItems) {
            val priorityIds = recommendedTtsItems.map { it.descriptor.id }.toSet()
            val rest =
                modelPacksState.speechPackItems.filter {
                    it.descriptor.packRole == ModelPackRole.SPEECH_TTS && it.descriptor.id !in priorityIds
                }
            recommendedTtsItems + rest
        }
    val allAsrItems =
        remember(modelPacksState.speechPackItems, recommendedAsrItems) {
            val priorityIds = recommendedAsrItems.map { it.descriptor.id }.toSet()
            val rest =
                modelPacksState.speechPackItems.filter {
                    it.descriptor.packRole == ModelPackRole.SPEECH_ASR && it.descriptor.id !in priorityIds
                }
            recommendedAsrItems + rest
        }

    fun triggerPackDownload(packId: String) {
        when (val res = core.modelPacks.downloadPack(packId)) {
            is PackDownloadOutcome.Failed -> onShowError(res.messageVi)
            is PackDownloadOutcome.Started,
            is PackDownloadOutcome.AlreadyInstalled,
            is PackDownloadOutcome.AlreadyDownloading,
            is PackDownloadOutcome.PromptRequired,
            -> Unit
        }
    }

    val isCloudActive = isCloudConfigured && learnerState.processingMode == ProcessingMode.CLOUD
    val processingLabel = if (isCloudActive) "AI đám mây (Cloud)" else "AI ngoại tuyến (Local)"

    // Dropdown selector card for AI Local vs AI Cloud
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .background(WordwayColors.SurfaceElevated)
                .border(1.5.dp, WordwayColors.BorderCrisp, RoundedCornerShape(18.dp))
                .clickable { showProcessingSheet = true }
                .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            WordwayText(
                text = "Chế độ xử lý AI",
                style = WordwayDesign.typography.labelNav,
                color = WordwayColors.InkSecondary,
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
                                if (isCloudActive) WordwayColors.BrandTangerine else WordwayColors.ActionGreenPrimary,
                            ),
                )
                WordwayText(
                    text = processingLabel,
                    style = WordwayDesign.typography.titleSmall,
                    color = WordwayColors.InkPrimary,
                )
            }
        }
        WordwayIcon(
            glyph = WordwayIconGlyph.CHEVRON_DOWN,
            tint = WordwayColors.InkSecondary,
            modifier = Modifier.size(18.dp),
        )
    }

    if (orderedCoreItems.isNotEmpty()) {
        OnboardingPackCategoryCard(
            title = "Trợ lý AI",
            badgeText = if (isCloudActive) "Tùy chọn" else "Trên máy",
            badgeBg = if (isCloudActive) WordwayColors.SurfaceTonal else WordwayColors.ActionGreenSoft,
            badgeInk = if (isCloudActive) WordwayColors.InkSecondary else WordwayColors.PamGoodInk,
            items = orderedCoreItems,
            recommendedIds = setOfNotNull(recommendedPackId),
            recommendedLabel = "Khuyên dùng cho máy này",
            onDownload = ::triggerPackDownload,
            onPause = { packId -> core.modelPacks.pauseDownload(packId) },
        )
    }

    if (allTtsItems.isNotEmpty()) {
        val isInstalled = allTtsItems.any { it.stage is PackStage.Installed }
        val isDownloading = allTtsItems.any { it.stage is PackStage.Downloading || it.stage is PackStage.Verifying }
        OnboardingPackCategoryCard(
            title = "Giọng đọc (TTS)",
            badgeText =
                when {
                    isInstalled -> "Đã cài"
                    isDownloading -> "Đang tải"
                    else -> "Bắt buộc"
                },
            badgeBg =
                when {
                    isInstalled -> WordwayColors.ActionGreenSoft
                    isDownloading -> WordwayColors.HeroPeachBg
                    else -> WordwayColors.SurfaceWarmActive
                },
            badgeInk = if (isInstalled) WordwayColors.PamGoodInk else WordwayColors.ActionOrangeInk,
            items = allTtsItems,
            recommendedIds = recommendedTtsItems.map { it.descriptor.id }.toSet(),
            recommendedLabel = if (allTtsItems.size > 1) "Khuyên dùng" else null,
            onDownload = ::triggerPackDownload,
            onPause = { packId -> core.modelPacks.pauseDownload(packId) },
        )
    }

    if (allAsrItems.isNotEmpty()) {
        val isInstalled = allAsrItems.any { it.stage is PackStage.Installed }
        val isDownloading = allAsrItems.any { it.stage is PackStage.Downloading || it.stage is PackStage.Verifying }
        OnboardingPackCategoryCard(
            title = "Nhận diện giọng nói (ASR)",
            badgeText =
                when {
                    isInstalled -> "Đã cài"
                    isDownloading -> "Đang tải"
                    else -> "Bắt buộc"
                },
            badgeBg =
                when {
                    isInstalled -> WordwayColors.ActionGreenSoft
                    isDownloading -> WordwayColors.HeroPeachBg
                    else -> WordwayColors.SurfaceWarmActive
                },
            badgeInk = if (isInstalled) WordwayColors.PamGoodInk else WordwayColors.ActionOrangeInk,
            items = allAsrItems,
            recommendedIds = recommendedAsrItems.take(1).map { it.descriptor.id }.toSet(),
            recommendedLabel = "Khuyên dùng",
            onDownload = ::triggerPackDownload,
            onPause = { packId -> core.modelPacks.pauseDownload(packId) },
        )
    }

    if (showProcessingSheet) {
        WordwayBottomSheet(
            title = "Chọn chế độ AI",
            onDismissRequest = { showProcessingSheet = false },
            badgeIcon = WordwayIconGlyph.SPARKLE,
            headerTint = WordwayColors.HeroPeachBg,
        ) {
            OnboardingProcessingOptionRow(
                title = "AI ngoại tuyến (Local)",
                subtitle = "Chạy trực tiếp trên máy, không cần mạng",
                selected = !isCloudActive,
                enabled = true,
                onClick = {
                    when (val res = core.learner.setProcessingMode(ProcessingMode.OFFLINE)) {
                        is LearnerMutationOutcome.Succeeded -> Unit
                        is LearnerMutationOutcome.Failed -> onShowError(res.messageVi)
                    }
                    if (learnerState.isCloudConsentActive) {
                        scope.launch { core.learner.withdrawCloudConsent() }
                    }
                    showProcessingSheet = false
                },
            )
            OnboardingProcessingOptionRow(
                title = "AI đám mây (Cloud)",
                subtitle =
                    if (isCloudConfigured) {
                        "Phản hồi nhanh khi có mạng, không cần tải AI nặng"
                    } else {
                        "Chưa cấu hình máy chủ đám mây trên bản dựng này"
                    },
                selected = isCloudActive,
                enabled = isCloudConfigured,
                onClick = {
                    showProcessingSheet = false
                    onRequestCloud()
                },
            )
        }
    }
}

@Composable
private fun OnboardingProcessingOptionRow(
    title: String,
    subtitle: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(16.dp)
    val bg =
        when {
            selected -> WordwayColors.HeroMintBg
            !enabled -> WordwayColors.SurfaceMuted
            else -> WordwayColors.CanvasCream
        }
    val border =
        if (selected) WordwayColors.ActionGreenPrimary else WordwayColors.BorderCrisp
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(bg)
                .border(if (selected) 1.8.dp else 1.2.dp, border, shape)
                .clickable(enabled = enabled, onClick = onClick)
                .padding(horizontal = 14.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            WordwayText(
                text = title,
                style = WordwayDesign.typography.titleSmall,
                color =
                    when {
                        !enabled -> WordwayColors.InkTertiary
                        selected -> WordwayColors.PamGoodInk
                        else -> WordwayColors.InkPrimary
                    },
            )
            WordwayText(
                text = subtitle,
                style = WordwayDesign.typography.bodySmall,
                color = if (enabled) WordwayColors.InkSecondary else WordwayColors.InkTertiary,
            )
        }
        if (selected) {
            Box(
                modifier =
                    Modifier
                        .size(26.dp)
                        .clip(CircleShape)
                        .background(WordwayColors.ActionGreenPrimary),
                contentAlignment = Alignment.Center,
            ) {
                WordwayIcon(
                    glyph = WordwayIconGlyph.CHECK,
                    tint = Color.White,
                    modifier = Modifier.size(15.dp),
                )
            }
        }
    }
}

@Composable
private fun OnboardingPackCategoryCard(
    title: String,
    badgeText: String,
    badgeBg: Color,
    badgeInk: Color,
    items: List<ModelPackItemUi>,
    recommendedIds: Set<String>,
    recommendedLabel: String?,
    onDownload: (String) -> Unit,
    onPause: (String) -> Unit,
) {
    WordwayCard(
        cornerRadius = 20.dp,
        containerColor = WordwayColors.SurfaceElevated,
        borderColor = WordwayColors.BorderCrisp,
        contentPadding = PaddingValues(16.dp),
        showBottomLip = false,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            WordwayText(
                text = title,
                style = WordwayDesign.typography.titleMedium,
                modifier = Modifier.weight(1f),
            )
            WordwayPillTag(
                text = badgeText,
                icon = if (badgeText == "Đã cài") WordwayIconGlyph.CHECK else null,
                background = badgeBg,
                contentColor = badgeInk,
                borderColor = null,
            )
        }
        items.forEach { packItem ->
            WordwayDivider()
            OnboardingCompactPackRow(
                item = packItem,
                recommendedTag = if (packItem.descriptor.id in recommendedIds) recommendedLabel else null,
                onDownload = { onDownload(packItem.descriptor.id) },
                onPause = { onPause(packItem.descriptor.id) },
            )
        }
    }
}

@Composable
private fun OnboardingCompactPackRow(
    item: ModelPackItemUi,
    recommendedTag: String?,
    onDownload: () -> Unit,
    onPause: () -> Unit,
) {
    val desc = item.descriptor
    val sizeLabel = WordwayDisplayLabels.formatBytesVi(desc.sizeBytes)
    val title = WordwayDisplayLabels.offlinePackFriendlyTitleVi(desc.id)
    val metaLine = if (!recommendedTag.isNullOrBlank()) "$sizeLabel — $recommendedTag" else sizeLabel
    val stage = item.stage

    Column(
        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                WordwayText(
                    text = title,
                    style = WordwayDesign.typography.titleSmall,
                    color = WordwayColors.InkPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                WordwayText(
                    text = metaLine,
                    style = WordwayDesign.typography.labelNav.copy(fontFeatureSettings = "tnum"),
                    color =
                        if (!recommendedTag.isNullOrBlank()) {
                            WordwayColors.PamGoodInk
                        } else {
                            WordwayColors.InkSecondary
                        },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            when (stage) {
                is PackStage.Installed -> {
                    Box(
                        modifier =
                            Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .background(WordwayColors.ActionGreenSoft)
                                .semantics { contentDescription = "Đã cài" },
                        contentAlignment = Alignment.Center,
                    ) {
                        WordwayIcon(
                            glyph = WordwayIconGlyph.CHECK,
                            tint = WordwayColors.PamGoodInk,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
                is PackStage.Downloading,
                is PackStage.Verifying,
                -> {
                    PackActionIconButton(
                        glyph = WordwayIconGlyph.PAUSE,
                        tint = WordwayColors.InkPrimary,
                        bg = WordwayColors.SurfaceTonal,
                        border = WordwayColors.BorderTonal,
                        contentDescription = "Tạm dừng tải",
                        onClick = onPause,
                    )
                }
                is PackStage.Paused,
                PackStage.NotDownloaded,
                -> {
                    PackActionIconButton(
                        glyph = WordwayIconGlyph.DOWNLOAD,
                        tint = WordwayColors.ActionOrangePrimary,
                        bg = WordwayColors.HeroPeachBg,
                        border = WordwayColors.ActionOrangePrimary,
                        contentDescription = if (stage is PackStage.Paused) "Tiếp tục tải" else "Tải về",
                        onClick = onDownload,
                    )
                }
                is PackStage.Failed -> {
                    PackActionIconButton(
                        glyph = WordwayIconGlyph.REFRESH,
                        tint = WordwayColors.DangerInk,
                        bg = WordwayColors.DangerSoft,
                        border = WordwayColors.DangerInk,
                        contentDescription = "Thử tải lại",
                        onClick = onDownload,
                    )
                }
                is PackStage.MirrorUnavailable -> {
                    Box(
                        modifier =
                            Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .background(WordwayColors.SurfaceMuted)
                                .semantics { contentDescription = "Chưa có" },
                        contentAlignment = Alignment.Center,
                    ) {
                        WordwayIcon(
                            glyph = WordwayIconGlyph.CLOSE,
                            tint = WordwayColors.InkTertiary,
                            modifier = Modifier.size(14.dp),
                        )
                    }
                }
            }
        }
        when (stage) {
            is PackStage.Downloading -> {
                WordwayProgressBar(
                    progress = item.progressFraction,
                    fillColor = WordwayColors.BrandTangerine,
                )
                val statusTail =
                    WordwayUiTextFormatters.formatPackDownloadStatusVi(
                        statusDetailVi = stage.statusDetailVi ?: item.statusDetailVi,
                        speedBytesPerSec = stage.speedBytesPerSec,
                        etaSeconds = stage.etaSeconds,
                    )
                WordwayText(
                    text = "${item.percent}% ($statusTail)",
                    style = WordwayDesign.typography.labelNav.copy(fontFeatureSettings = "tnum"),
                    color = WordwayColors.ActionOrangeInk,
                )
            }
            is PackStage.Verifying -> {
                WordwayProgressBar(
                    progress = 1f,
                    fillColor = WordwayColors.ActionGreenPrimary,
                )
                WordwayText(
                    text =
                        WordwayUiTextFormatters.formatPackVerifyStatusVi(
                            statusDetailVi = stage.statusDetailVi ?: item.statusDetailVi,
                        ),
                    style = WordwayDesign.typography.labelNav.copy(fontFeatureSettings = "tnum"),
                    color = WordwayColors.PamGoodInk,
                )
            }
            is PackStage.Paused -> {
                if (item.downloadedBytes > 0L && item.totalBytes > 0L) {
                    WordwayProgressBar(
                        progress = item.progressFraction,
                        fillColor = WordwayColors.BrandTangerine,
                    )
                    WordwayText(
                        text = "Tạm dừng ${item.percent}%",
                        style = WordwayDesign.typography.labelNav.copy(fontFeatureSettings = "tnum"),
                        color = WordwayColors.InkSecondary,
                    )
                }
            }
            is PackStage.Failed -> {
                WordwayText(
                    text = item.errorMessageVi ?: stage.messageVi,
                    style = WordwayDesign.typography.labelNav,
                    color = WordwayColors.DangerInk,
                )
            }
            else -> Unit
        }
    }
}

@Composable
internal fun PackActionIconButton(
    glyph: WordwayIconGlyph,
    tint: Color,
    bg: Color,
    border: Color,
    contentDescription: String,
    onClick: () -> Unit,
) {
    Box(
        modifier =
            Modifier
                .size(40.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(bg)
                .border(1.4.dp, border, RoundedCornerShape(12.dp))
                .semantics { this.contentDescription = contentDescription }
                .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        WordwayIcon(
            glyph = glyph,
            tint = tint,
            modifier = Modifier.size(18.dp),
        )
    }
}

@Composable
private fun OnboardingMascotSpeechRow(
    pose: WordwayMascotPose,
    messageVi: String,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        WordwayMascotView(
            pose = pose,
            height = 92.dp,
            animated = true,
            showShadow = false,
        )
        PointedSpeechBubble(
            text = messageVi,
            tailPosition = SpeechBubbleTailPosition.LEFT,
            modifier = Modifier.weight(1f),
        )
    }
}

private enum class SpeechBubbleTailPosition {
    LEFT,
    BOTTOM,
}

@Composable
private fun PointedSpeechBubble(
    text: String,
    tailPosition: SpeechBubbleTailPosition,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(20.dp)
    if (tailPosition == SpeechBubbleTailPosition.BOTTOM) {
        Column(
            modifier = modifier,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .clip(shape)
                        .background(WordwayColors.SurfaceElevated)
                        .border(1.8.dp, WordwayColors.BorderCrisp, shape)
                        .padding(horizontal = 18.dp, vertical = 14.dp),
                contentAlignment = Alignment.Center,
            ) {
                WordwayText(
                    text = text,
                    style = WordwayDesign.typography.titleMedium,
                    color = WordwayColors.InkPrimary,
                    textAlign = TextAlign.Center,
                )
            }
            Canvas(modifier = Modifier.size(width = 22.dp, height = 10.dp).offset(y = (-2).dp)) {
                val triangle =
                    Path().apply {
                        moveTo(0f, 0f)
                        lineTo(size.width / 2f, size.height)
                        lineTo(size.width, 0f)
                        close()
                    }
                drawPath(triangle, color = WordwayColors.SurfaceElevated)
                drawLine(
                    color = WordwayColors.BorderCrisp,
                    start = Offset(0f, 0f),
                    end = Offset(size.width / 2f, size.height),
                    strokeWidth = 1.8.dp.toPx(),
                )
                drawLine(
                    color = WordwayColors.BorderCrisp,
                    start = Offset(size.width, 0f),
                    end = Offset(size.width / 2f, size.height),
                    strokeWidth = 1.8.dp.toPx(),
                )
            }
        }
    } else {
        Row(
            modifier = modifier,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Canvas(modifier = Modifier.size(width = 10.dp, height = 18.dp).offset(x = 2.dp)) {
                val triangle =
                    Path().apply {
                        moveTo(size.width, 0f)
                        lineTo(0f, size.height / 2f)
                        lineTo(size.width, size.height)
                        close()
                    }
                drawPath(triangle, color = WordwayColors.SurfaceElevated)
                drawLine(
                    color = WordwayColors.BorderCrisp,
                    start = Offset(size.width, 0f),
                    end = Offset(0f, size.height / 2f),
                    strokeWidth = 1.8.dp.toPx(),
                )
                drawLine(
                    color = WordwayColors.BorderCrisp,
                    start = Offset(size.width, size.height),
                    end = Offset(0f, size.height / 2f),
                    strokeWidth = 1.8.dp.toPx(),
                )
            }
            Box(
                modifier =
                    Modifier
                        .weight(1f)
                        .clip(shape)
                        .background(WordwayColors.SurfaceElevated)
                        .border(1.8.dp, WordwayColors.BorderCrisp, shape)
                        .padding(horizontal = 16.dp, vertical = 12.dp),
            ) {
                WordwayText(
                    text = text,
                    style = WordwayDesign.typography.titleSmall,
                    color = WordwayColors.InkPrimary,
                )
            }
        }
    }
}

@Composable
private fun OnboardingSelectableTile(
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val shape = RoundedCornerShape(18.dp)
    val faceColor = if (selected) WordwayColors.HeroPeachBg else WordwayColors.SurfaceElevated
    val borderColor = if (selected) WordwayColors.ActionOrangePrimary else WordwayColors.BorderCrisp
    val lipColor = if (selected) WordwayColors.BrandTangerineLip else WordwayColors.LipNeutral

    Box(
        modifier =
            modifier
                .fillMaxWidth()
                .clickable(
                    interactionSource = interactionSource,
                    indication = null,
                    onClick = onClick,
                ),
    ) {
        Box(
            modifier =
                Modifier
                    .matchParentSize()
                    .padding(top = 3.5.dp)
                    .clip(shape)
                    .background(lipColor),
        )
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(bottom = 3.5.dp)
                    .offset(y = if (pressed) 2.dp else 0.dp)
                    .clip(shape)
                    .background(faceColor)
                    .border(if (selected) 2.dp else 1.5.dp, borderColor, shape)
                    .padding(horizontal = 14.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            content = content,
        )
    }
}
