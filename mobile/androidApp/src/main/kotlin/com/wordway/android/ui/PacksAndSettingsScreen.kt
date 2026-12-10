package com.wordway.android.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.wordway.android.BuildConfig
import com.wordway.android.platform.WordwayAndroidHaptics
import com.wordway.shared.contracts.ModelPackTier
import com.wordway.shared.core.CorePackActivationOutcome
import com.wordway.shared.core.LanguageCode
import com.wordway.shared.core.LearnerMutationOutcome
import com.wordway.shared.core.Level
import com.wordway.shared.core.Persona
import com.wordway.shared.core.ProcessingMode
import com.wordway.shared.core.TargetLanguage
import com.wordway.shared.core.ThirdPartyLicenseBadge
import com.wordway.shared.core.ThirdPartyNoticeItem
import com.wordway.shared.core.ThirdPartyNoticeParser
import com.wordway.shared.core.TrackMutationOutcome
import com.wordway.shared.core.WordwayCore
import com.wordway.shared.core.WordwayDisplayLabels
import com.wordway.shared.core.WordwayUiTextFormatters
import com.wordway.shared.core.packs.BenchmarkTriggerOutcome
import com.wordway.shared.core.packs.BenchmarkUiState
import com.wordway.shared.core.packs.ModelPackCatalog
import com.wordway.shared.core.packs.ModelPackItemUi
import com.wordway.shared.core.packs.ModelPackRole
import com.wordway.shared.core.packs.PackDownloadOutcome
import com.wordway.shared.core.packs.PackPrompt
import com.wordway.shared.core.packs.PackPromptChoice
import com.wordway.shared.core.packs.PackRemoveOutcome
import com.wordway.shared.core.packs.PackStage
import com.wordway.shared.core.speech.CompositeNeuralTextToSpeechPort
import com.wordway.shared.core.speech.SoundCue
import com.wordway.shared.core.speech.TtsOrchestrator
import kotlinx.coroutines.launch
import java.util.Locale

private enum class SettingsPickerKind {
    LANGUAGE,
    LEVEL,
    PERSONA,
    PROCESSING,
}

internal fun ttsEngineDisplayLabelVi(engineId: String?): String? =
    when (engineId) {
        null -> null
        ModelPackCatalog.SPEECH_TTS_SUPERTONIC3_PACK_ID -> "Giọng ngoại tuyến"
        CompositeNeuralTextToSpeechPort.ENGINE_SYSTEM_TTS -> "Giọng hệ thống"
        else -> WordwayDisplayLabels.offlinePackFriendlyTitleVi(engineId)
    }

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PacksAndSettingsScreen(
    core: WordwayCore,
    ttsOrchestrator: TtsOrchestrator,
    isCloudConfigured: Boolean = false,
    onShowError: (String) -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val view = LocalView.current
    val toast = LocalWordwayToast.current
    val learnerState by core.learner.state.collectAsState()
    val modelPacksState by core.modelPacks.state.collectAsState()
    val ttsPrefs by ttsOrchestrator.preferences.collectAsState()
    val ttsState by ttsOrchestrator.state.collectAsState()
    val lastTtsEngineUsed by core.lastTtsEngineUsed.collectAsState()
    val lastOnnxTtsFallbackReason by core.lastOnnxTtsFallbackReason.collectAsState()
    val lastAsrEngineUsed by core.lastAsrEngineUsed.collectAsState()
    val lastOnnxAsrFallbackReason by core.lastOnnxAsrFallbackReason.collectAsState()
    val learner = learnerState.learner
    val activeTrack = learnerState.activeTrack
    val hapticsEnabled = learner.hapticsEnabled

    var activePicker by remember { mutableStateOf<SettingsPickerKind?>(null) }
    var showOssLicensesSheet by remember { mutableStateOf(false) }
    var showRawOssNotice by remember { mutableStateOf(false) }
    var showDiagnostics by remember { mutableStateOf(false) }
    var isTestingTts by remember { mutableStateOf(false) }
    var cameraGranted by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED,
        )
    }
    var micGranted by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED,
        )
    }

    val cameraPermissionLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            cameraGranted =
                granted ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        }
    val micPermissionLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            micGranted =
                granted ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
        }

    // Re-read permission status when returning from the system app-settings screen.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer =
            LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) {
                    cameraGranted =
                        ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                        PackageManager.PERMISSION_GRANTED
                    micGranted =
                        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                        PackageManager.PERMISSION_GRANTED
                }
            }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val activeCoreDescriptor = modelPacksState.activeCorePackDescriptor
    val ossNoticeText =
        remember(context) {
            runCatching {
                context.assets
                    .open("THIRD_PARTY_NOTICE.txt")
                    .bufferedReader()
                    .use { it.readText() }
            }.getOrElse {
                "Wordway sử dụng Gemma 4 (Apache 2.0), Google AI Edge LiteRT-LM (Apache 2.0), " +
                    "ONNX Runtime (MIT), Kotlin Multiplatform, Jetpack Compose, SQLDelight, " +
                    "Nunito & Be Vietnam Pro (SIL OFL 1.1)."
            }
        }
    val parsedOssNotice = remember(ossNoticeText) { ThirdPartyNoticeParser.parse(ossNoticeText) }

    fun playTapFeedback() {
        core.playSoundEffect(SoundCue.TAP)
        WordwayAndroidHaptics.performTap(view, hapticsEnabled)
    }

    fun openAppSettings() {
        runCatching {
            val intent =
                Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", context.packageName, null),
                )
            context.startActivity(intent)
        }
    }

    fun openExternalUrl(url: String) {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return
        val opened =
            runCatching {
                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(trimmed))
                context.startActivity(intent)
                true
            }.getOrDefault(false)
        if (!opened) {
            toast.show("Không mở được trình duyệt cho liên kết $trimmed.", WordwayToastKind.ERROR)
        }
    }

    fun startPackDownload(packId: String) {
        when (val res = core.modelPacks.downloadPack(packId)) {
            is PackDownloadOutcome.Failed -> onShowError(res.messageVi)
            is PackDownloadOutcome.Started,
            is PackDownloadOutcome.AlreadyInstalled,
            is PackDownloadOutcome.AlreadyDownloading,
            is PackDownloadOutcome.PromptRequired,
            -> Unit
        }
    }

    fun removePack(packId: String) {
        when (val res = core.modelPacks.removePack(packId)) {
            is PackRemoveOutcome.Removed -> Unit
            is PackRemoveOutcome.Failed -> onShowError(res.messageVi)
        }
    }

    val activeLanguage = activeTrack?.targetLanguage ?: TargetLanguage.EN
    val scaleName = WordwayDisplayLabels.levelScaleName(activeLanguage)
    val currentLevelLabel = WordwayDisplayLabels.levelCode(activeLanguage, activeTrack?.level ?: Level.A2)
    val processingValueLabel =
        if (isCloudConfigured && learnerState.processingMode == ProcessingMode.CLOUD) {
            "AI đám mây"
        } else {
            "Ngoại tuyến"
        }

    Box(modifier = Modifier.fillMaxSize().background(WordwayColors.CanvasCream)) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding =
                PaddingValues(
                    start = 16.dp,
                    top = 16.dp,
                    end = 16.dp,
                    bottom = 24.dp,
                ),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item {
                WordwayText(
                    text = "Cài đặt",
                    style = WordwayDesign.typography.headlineLarge,
                    color = WordwayColors.InkPrimary,
                )
            }

            // Group 1: Học tập
            item {
                WordwayCard(cornerRadius = 20.dp, contentPadding = PaddingValues(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        WordwayText(
                            text = "Học tập",
                            style = WordwayDesign.typography.titleLarge,
                        )
                        WordwayText(
                            text = "Ngôn ngữ gốc: Tiếng Việt",
                            style = WordwayDesign.typography.labelNav,
                            color = WordwayColors.InkSecondary,
                        )
                    }
                    SettingsSelectRow(
                        label = "Ngôn ngữ đang học",
                        value = WordwayDisplayLabels.targetLanguageNameVi(activeLanguage),
                        onClick = {
                            playTapFeedback()
                            activePicker = SettingsPickerKind.LANGUAGE
                        },
                    )
                    WordwayDivider()
                    SettingsSelectRow(
                        label = "Trình độ ($scaleName)",
                        value = currentLevelLabel,
                        onClick = {
                            playTapFeedback()
                            activePicker = SettingsPickerKind.LEVEL
                        },
                    )
                    WordwayDivider()
                    SettingsSelectRow(
                        label = "Phong cách gia sư",
                        value = learner.persona.displayNameVi,
                        onClick = {
                            playTapFeedback()
                            activePicker = SettingsPickerKind.PERSONA
                        },
                    )
                }
            }

            // Group 2: Âm thanh & Trải nghiệm
            item {
                WordwayCard(cornerRadius = 20.dp, contentPadding = PaddingValues(16.dp)) {
                    WordwayText(
                        text = "Âm thanh & Trải nghiệm",
                        style = WordwayDesign.typography.titleLarge,
                    )
                    ToggleRow(
                        label = "Hiệu ứng âm thanh",
                        checked = learner.soundEffectsEnabled,
                        onCheckedChange = { enabled ->
                            core.learner.setAudioPreferences(
                                soundEffectsEnabled = enabled,
                                backgroundMusicEnabled = learner.backgroundMusicEnabled,
                                hapticsEnabled = learner.hapticsEnabled,
                            )
                            if (enabled) {
                                core.playSoundEffect(SoundCue.TAP)
                            }
                        },
                    )
                    WordwayDivider()
                    ToggleRow(
                        label = "Nhạc nền vui nhộn",
                        checked = learner.backgroundMusicEnabled,
                        onCheckedChange = { enabled ->
                            core.learner.setAudioPreferences(
                                soundEffectsEnabled = learner.soundEffectsEnabled,
                                backgroundMusicEnabled = enabled,
                                hapticsEnabled = learner.hapticsEnabled,
                            )
                        },
                    )
                    WordwayDivider()
                    ToggleRow(
                        label = "Rung phản hồi",
                        checked = learner.hapticsEnabled,
                        onCheckedChange = { enabled ->
                            core.learner.setAudioPreferences(
                                soundEffectsEnabled = learner.soundEffectsEnabled,
                                backgroundMusicEnabled = learner.backgroundMusicEnabled,
                                hapticsEnabled = enabled,
                            )
                            if (enabled) {
                                WordwayAndroidHaptics.performSuccess(view, enabled = true)
                            }
                        },
                    )
                    WordwayDivider()
                    ToggleRow(
                        label = "Tự động phát âm",
                        checked = learner.ttsAutoPlay && ttsPrefs.autoPlay,
                        onCheckedChange = { enabled ->
                            core.learner.setTtsAutoPlay(enabled)
                        },
                    )
                    WordwayDivider()
                    ToggleRow(
                        label = "Tự lưu thẻ",
                        checked = learner.autoSave,
                        onCheckedChange = { core.learner.setAutoSave(it) },
                    )
                }
            }

            // Group 3: AI & Gói ngoại tuyến
            item {
                WordwayCard(cornerRadius = 20.dp, contentPadding = PaddingValues(16.dp)) {
                    WordwayText(
                        text = "AI & Gói ngoại tuyến",
                        style = WordwayDesign.typography.titleLarge,
                    )
                    SettingsSelectRow(
                        label = "Chế độ xử lý",
                        value = processingValueLabel,
                        enabled = isCloudConfigured,
                        onClick = {
                            playTapFeedback()
                            activePicker = SettingsPickerKind.PROCESSING
                        },
                    )
                    WordwayDivider()
                    ToggleRow(
                        label = "Tiết kiệm pin khi xử lý ảnh",
                        checked = learner.batterySaver,
                        onCheckedChange = { core.learner.setBatterySaver(it) },
                    )
                    WordwayDivider()
                    ToggleRow(
                        label = "Cho phép tải gói bằng 4G/5G",
                        checked = modelPacksState.allowCellularDownload,
                        onCheckedChange = { core.modelPacks.setAllowCellularDownload(it) },
                    )

                    if (modelPacksState.visibleV1Items.isNotEmpty()) {
                        WordwayDivider()
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            WordwayText(
                                text = "Trợ lý AI",
                                style = WordwayDesign.typography.titleSmall,
                            )
                            modelPacksState.visibleV1Items.forEach { packItem ->
                                OfflineModelPackRowCard(
                                    item = packItem,
                                    isRecommended = packItem.descriptor.id == learnerState.recommendedOfflinePackId,
                                    isPreferredTts = false,
                                    allowCellularDownload = modelPacksState.allowCellularDownload,
                                    onDownload = { startPackDownload(packItem.descriptor.id) },
                                    onPause = { core.modelPacks.pauseDownload(packItem.descriptor.id) },
                                    onActivate = {
                                        when (val res = core.modelPacks.activateCorePack(packItem.descriptor.id)) {
                                            is CorePackActivationOutcome.Activated -> Unit
                                            is CorePackActivationOutcome.Failed -> onShowError(res.messageVi)
                                        }
                                    },
                                    onRemove = { removePack(packItem.descriptor.id) },
                                )
                            }
                        }
                    }

                    val ttsPackItems =
                        remember(modelPacksState.speechPackItems) {
                            modelPacksState.speechPackItems.filter {
                                it.descriptor.packRole == ModelPackRole.SPEECH_TTS
                            }
                        }
                    val asrPackItems =
                        remember(modelPacksState.speechPackItems) {
                            modelPacksState.speechPackItems.filter {
                                it.descriptor.packRole == ModelPackRole.SPEECH_ASR
                            }
                        }

                    @Composable
                    fun renderSpeechPackCard(speechItem: ModelPackItemUi) {
                        val isTtsPack = speechItem.descriptor.packRole == ModelPackRole.SPEECH_TTS
                        OfflineModelPackRowCard(
                            item = speechItem,
                            isRecommended = false,
                            isPreferredTts = isTtsPack && learner.preferredTtsPackId == speechItem.descriptor.id,
                            allowCellularDownload = modelPacksState.allowCellularDownload,
                            isTestingTts =
                                isTtsPack && (isTestingTts || ttsState.isSynthesizing || ttsState.isSpeaking),
                            isSynthesizingTts = isTtsPack && ttsState.isSynthesizing,
                            onTestSpeak =
                                if (isTtsPack) {
                                    {
                                        playTapFeedback()
                                        val sampleLang =
                                            activeTrack?.targetLanguage?.languageCode ?: LanguageCode.VI
                                        val sampleText = WordwayDisplayLabels.ttsSamplePhrase(sampleLang)
                                        scope.launch {
                                            isTestingTts = true
                                            try {
                                                ttsOrchestrator.speakText(
                                                    text = sampleText,
                                                    language = sampleLang,
                                                )
                                            } finally {
                                                isTestingTts = false
                                            }
                                        }
                                    }
                                } else {
                                    null
                                },
                            onDownload = { startPackDownload(speechItem.descriptor.id) },
                            onPause = { core.modelPacks.pauseDownload(speechItem.descriptor.id) },
                            onActivate = {
                                if (isTtsPack) {
                                    playTapFeedback()
                                    core.learner.setPreferredTtsPackId(speechItem.descriptor.id)
                                }
                            },
                            onRemove = { removePack(speechItem.descriptor.id) },
                        )
                    }

                    if (ttsPackItems.isNotEmpty()) {
                        val hasInstalledTts = ttsPackItems.any { it.stage is PackStage.Installed }
                        WordwayDivider()
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                WordwayText(
                                    text = "Giọng đọc (TTS)",
                                    style = WordwayDesign.typography.titleSmall,
                                )
                                if (!hasInstalledTts) {
                                    WordwayPillTag(
                                        text = "Bắt buộc · chưa tải",
                                        background = WordwayColors.SurfaceWarmActive,
                                        contentColor = WordwayColors.ActionOrangeInk,
                                        borderColor = WordwayColors.BorderTonal,
                                    )
                                }
                            }
                            ttsPackItems.forEach { renderSpeechPackCard(it) }
                        }
                    }

                    if (asrPackItems.isNotEmpty()) {
                        val hasInstalledAsr = asrPackItems.any { it.stage is PackStage.Installed }
                        WordwayDivider()
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                WordwayText(
                                    text = "Nhận diện giọng nói (ASR)",
                                    style = WordwayDesign.typography.titleSmall,
                                )
                                if (!hasInstalledAsr) {
                                    WordwayPillTag(
                                        text = "Bắt buộc · chưa tải",
                                        background = WordwayColors.SurfaceWarmActive,
                                        contentColor = WordwayColors.ActionOrangeInk,
                                        borderColor = WordwayColors.BorderTonal,
                                    )
                                }
                            }
                            asrPackItems.forEach { renderSpeechPackCard(it) }
                        }
                    }
                }
            }

            // Group 4: Quyền riêng tư (tự ẩn hoàn toàn khi Camera & Micro đã bật)
            if (!cameraGranted || !micGranted) {
                item {
                    WordwayCard(cornerRadius = 20.dp, contentPadding = PaddingValues(16.dp)) {
                        WordwayText(
                            text = "Quyền riêng tư",
                            style = WordwayDesign.typography.titleLarge,
                        )
                        if (!cameraGranted) {
                            PermissionStatusRow(
                                label = "Quyền Camera",
                                onRequest = { cameraPermissionLauncher.launch(Manifest.permission.CAMERA) },
                                onOpenSettings = { openAppSettings() },
                            )
                        }
                        if (!cameraGranted && !micGranted) {
                            WordwayDivider()
                        }
                        if (!micGranted) {
                            PermissionStatusRow(
                                label = "Quyền Micro",
                                onRequest = { micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO) },
                                onOpenSettings = { openAppSettings() },
                            )
                        }
                    }
                }
            }

            // Group 5: Thông tin & Pháp lý + Collapsed Chẩn đoán thiết bị (Nâng cao)
            item {
                WordwayCard(cornerRadius = 20.dp, contentPadding = PaddingValues(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        WordwayText(
                            text = "Thông tin & Pháp lý",
                            style = WordwayDesign.typography.titleLarge,
                        )
                        WordwayPillTag(
                            text = "v${BuildConfig.WORDWAY_APP_VERSION}",
                            background = WordwayColors.SurfaceTonal,
                            contentColor = WordwayColors.InkSecondary,
                            borderColor = null,
                        )
                    }
                    WordwayText(
                        text = "AI hỗ trợ học tập, không thay thế chứng chỉ chính thức.",
                        style = WordwayDesign.typography.bodySmall,
                        color = WordwayColors.InkSecondary,
                    )
                    WordwaySecondaryButton(
                        text = "Giấy phép mã nguồn mở & Mô hình",
                        compact = true,
                        modifier = Modifier.fillMaxWidth(),
                        onClick = { showOssLicensesSheet = true },
                    )
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        LegalLinkRow(
                            text = "Chính sách bảo mật",
                            onClick = { openExternalUrl(BuildConfig.WORDWAY_PRIVACY_POLICY_URL) },
                        )
                        WordwayDivider()
                        LegalLinkRow(
                            text = "Điều khoản sử dụng",
                            onClick = { openExternalUrl(BuildConfig.WORDWAY_TERMS_URL) },
                        )
                    }

                    WordwayDivider()

                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 44.dp)
                                .clickable { showDiagnostics = !showDiagnostics },
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            WordwayText(
                                text = "Chẩn đoán thiết bị (Nâng cao)",
                                style = WordwayDesign.typography.titleSmall,
                            )
                            WordwayText(
                                text = "RAM, độ trễ & đo tốc độ AI",
                                style = WordwayDesign.typography.bodySmall,
                                color = WordwayColors.InkSecondary,
                            )
                        }
                        WordwayIcon(
                            glyph = if (showDiagnostics) WordwayIconGlyph.CHEVRON_UP else WordwayIconGlyph.CHEVRON_DOWN,
                            tint = WordwayColors.InkSecondary,
                            modifier = Modifier.size(20.dp),
                        )
                    }

                    if (showDiagnostics) {
                        val assessment = learnerState.deviceAssessment
                        val lastBench = learner.lastBenchmark
                        if (assessment != null) {
                            val caps = assessment.capabilities
                            WordwayText(
                                text =
                                    "RAM ${caps.totalRamMb} MB · Trống ${caps.freeStorageMb} MB · " +
                                        if (caps.hasNpuOrNeuralEngine) "Có tăng tốc phần cứng" else "CPU chuẩn",
                                style = WordwayDesign.typography.labelChip.copy(fontFeatureSettings = "tnum"),
                                color = WordwayColors.InkSecondary,
                            )
                            if (assessment.limitations.isNotEmpty()) {
                                val friendlyLimitations =
                                    assessment.limitations.joinToString(", ") {
                                        WordwayDisplayLabels.deviceLimitationVi(it)
                                    }
                                WordwayText(
                                    text = "Lưu ý: $friendlyLimitations.",
                                    style = WordwayDesign.typography.bodySmall,
                                    color = WordwayColors.ActionOrangeInk,
                                )
                            }
                        }
                        if (lastBench != null) {
                            val passed = lastBench.passedLatencyThreshold()
                            WordwayText(
                                text =
                                    "Lần đo gần nhất: ${lastBench.ttftMs} ms · " +
                                        "${String.format(Locale.US, "%.1f", lastBench.decodeTokensPerSec)} tok/s · " +
                                        "RAM ~${lastBench.ramUsedMb} MB (${if (passed) "mượt" else "hơi chậm"})",
                                style = WordwayDesign.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                                color = WordwayColors.InkPrimary,
                            )
                        }
                        val ttsEngineLabel = ttsEngineDisplayLabelVi(lastTtsEngineUsed) ?: "Chưa chạy"
                        val asrEngineLabel =
                            lastAsrEngineUsed?.let { engineId ->
                                if (engineId == "system") {
                                    "Hệ thống"
                                } else {
                                    WordwayDisplayLabels.offlinePackFriendlyTitleVi(engineId)
                                }
                            } ?: "Chưa chạy"
                        WordwayText(
                            text = "Giọng đọc gần nhất: $ttsEngineLabel · Nhận giọng gần nhất: $asrEngineLabel",
                            style = WordwayDesign.typography.bodySmall,
                            color = WordwayColors.InkSecondary,
                        )
                        lastOnnxTtsFallbackReason?.let { reason ->
                            PackNoticeBox(
                                text = "TTS dự phòng: $reason",
                                isError = true,
                            )
                        }
                        lastOnnxAsrFallbackReason?.let { reason ->
                            PackNoticeBox(
                                text = "ASR dự phòng: $reason",
                                isError = true,
                            )
                        }
                        when (val bench = modelPacksState.benchmark) {
                            BenchmarkUiState.Idle -> Unit
                            is BenchmarkUiState.Running -> {
                                WordwayInlineFeedback(text = "Đang đo tốc độ AI trên máy...")
                            }
                            is BenchmarkUiState.Completed -> {
                                WordwayInlineFeedback(text = bench.summaryVi)
                            }
                            is BenchmarkUiState.Failed -> {
                                WordwayInlineFeedback(text = bench.messageVi, isError = true)
                            }
                        }
                        if (activeCoreDescriptor != null) {
                            val isBenchRunning = modelPacksState.benchmark is BenchmarkUiState.Running
                            val packName =
                                WordwayDisplayLabels.offlinePackFriendlyTitleVi(activeCoreDescriptor.id)
                            WordwaySecondaryButton(
                                text =
                                    if (isBenchRunning) {
                                        "Đang đo tốc độ AI trên máy..."
                                    } else {
                                        "Đo tốc độ ($packName)"
                                    },
                                compact = true,
                                enabled = !isBenchRunning,
                                onClick = {
                                    when (val res = core.modelPacks.runBenchmark(activeCoreDescriptor.id)) {
                                        is BenchmarkTriggerOutcome.Started,
                                        is BenchmarkTriggerOutcome.AlreadyRunning,
                                        -> Unit
                                        is BenchmarkTriggerOutcome.NotInstalled -> onShowError(res.messageVi)
                                        BenchmarkTriggerOutcome.Unavailable ->
                                            onShowError("Chức năng đo tốc độ chưa khả dụng trên thiết bị này.")
                                        is BenchmarkTriggerOutcome.Failed -> onShowError(res.messageVi)
                                    }
                                },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
            }
        }
    }

    when (activePicker) {
        SettingsPickerKind.LANGUAGE -> {
            WordwayBottomSheet(
                title = "Ngôn ngữ đang học",
                subtitle = "Ngôn ngữ gốc: Tiếng Việt",
                onDismissRequest = { activePicker = null },
                badgeIcon = WordwayIconGlyph.GLOBE,
                headerTint = WordwayColors.HeroPeachBg,
            ) {
                WordwayDisplayLabels.supportedV1TargetLanguages.forEach { lang ->
                    val existing = learnerState.tracks.firstOrNull { it.targetLanguage == lang }
                    val scaleLabel = WordwayDisplayLabels.levelScaleName(lang)
                    SettingsPickerOptionRow(
                        title = WordwayDisplayLabels.targetLanguageNameVi(lang),
                        subtitle = "Thang trình độ $scaleLabel",
                        selected = activeTrack?.targetLanguage == lang,
                        onClick = {
                            playTapFeedback()
                            val outcome =
                                if (existing != null) {
                                    core.learner.switchActiveTrack(existing.id)
                                } else {
                                    core.learner.createTrack(targetLanguage = lang, level = Level.A2)
                                }
                            when (outcome) {
                                is TrackMutationOutcome.Succeeded -> Unit
                                is TrackMutationOutcome.Failed -> onShowError(outcome.messageVi)
                            }
                            activePicker = null
                        },
                    )
                }
            }
        }
        SettingsPickerKind.LEVEL -> {
            WordwayBottomSheet(
                title = "Trình độ ($scaleName)",
                onDismissRequest = { activePicker = null },
                badgeIcon = WordwayIconGlyph.STAR,
                headerTint = WordwayColors.HeroMintBg,
            ) {
                Level.entries.forEach { level ->
                    SettingsPickerOptionRow(
                        title = WordwayDisplayLabels.levelCode(activeLanguage, level),
                        subtitle = WordwayDisplayLabels.levelDescriptionVi(level),
                        selected = activeTrack?.level == level,
                        onClick = {
                            val trackId = activeTrack?.id
                            if (trackId != null) {
                                playTapFeedback()
                                when (val res = core.learner.updateTrackLevel(trackId, level)) {
                                    is TrackMutationOutcome.Succeeded -> Unit
                                    is TrackMutationOutcome.Failed -> onShowError(res.messageVi)
                                }
                            }
                            activePicker = null
                        },
                    )
                }
            }
        }
        SettingsPickerKind.PERSONA -> {
            WordwayBottomSheet(
                title = "Phong cách gia sư",
                onDismissRequest = { activePicker = null },
                badgeIcon = WordwayIconGlyph.CHAT_BUBBLE,
                headerTint = WordwayColors.HeroPeachBg,
            ) {
                Persona.entries.forEach { persona ->
                    SettingsPickerOptionRow(
                        title = persona.displayNameVi,
                        subtitle = persona.descriptionVi,
                        selected = learner.persona == persona,
                        onClick = {
                            playTapFeedback()
                            core.learner.setPersona(persona)
                            activePicker = null
                        },
                    )
                }
            }
        }
        SettingsPickerKind.PROCESSING -> {
            WordwayBottomSheet(
                title = "Chế độ xử lý AI",
                onDismissRequest = { activePicker = null },
                badgeIcon = WordwayIconGlyph.SPARKLE,
                headerTint = WordwayColors.HeroPeachBg,
            ) {
                SettingsPickerOptionRow(
                    title = "Ngoại tuyến",
                    subtitle = "Xử lý trực tiếp trên máy",
                    selected = learnerState.processingMode == ProcessingMode.OFFLINE,
                    onClick = {
                        playTapFeedback()
                        when (val res = core.learner.setProcessingMode(ProcessingMode.OFFLINE)) {
                            is LearnerMutationOutcome.Succeeded -> Unit
                            is LearnerMutationOutcome.Failed -> onShowError(res.messageVi)
                        }
                        if (learnerState.isCloudConsentActive) {
                            scope.launch { core.learner.withdrawCloudConsent() }
                        }
                        activePicker = null
                    },
                )
                SettingsPickerOptionRow(
                    title = "AI đám mây",
                    subtitle = "Nhanh hơn khi có mạng · Ảnh không lưu sau xử lý",
                    selected = learnerState.processingMode == ProcessingMode.CLOUD,
                    onClick = {
                        playTapFeedback()
                        activePicker = null
                        CloudConsentGate.requestCloudProcessing(core = core, onError = onShowError)
                    },
                )
            }
        }
        null -> Unit
    }

    if (showOssLicensesSheet) {
        WordwayBottomSheet(
            title = "Giấy phép mã nguồn mở",
            subtitle = "Mô hình AI, thư viện & phông chữ",
            onDismissRequest = {
                showOssLicensesSheet = false
                showRawOssNotice = false
            },
            badgeIcon = WordwayIconGlyph.LIBRARY,
            headerTint = WordwayColors.HeroMintBg,
            footer = {
                WordwayPrimaryButton(
                    text = "Đóng",
                    tone = WordwayButtonTone.TANGERINE,
                    compact = true,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        showOssLicensesSheet = false
                        showRawOssNotice = false
                    },
                )
            },
        ) {
            parsedOssNotice.disclaimer?.let { disclaimer ->
                WordwayCard(
                    cornerRadius = 18.dp,
                    contentPadding = PaddingValues(14.dp),
                    containerColor = WordwayColors.HeroPeachBg,
                    borderColor = WordwayColors.BorderTonal,
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        WordwayIcon(
                            glyph = WordwayIconGlyph.SPARKLE,
                            tint = WordwayColors.ActionOrangePrimary,
                            modifier = Modifier.size(16.dp),
                        )
                        WordwayText(
                            text = "Lưu ý học tập AI",
                            style = WordwayDesign.typography.titleSmall,
                            color = WordwayColors.ActionOrangeInk,
                        )
                    }
                    WordwayText(
                        text = disclaimer,
                        style = WordwayDesign.typography.bodySmall,
                        color = WordwayColors.InkPrimary,
                    )
                }
            }

            parsedOssNotice.sections.forEach { section ->
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier =
                                Modifier
                                    .size(24.dp)
                                    .clip(CircleShape)
                                    .background(WordwayColors.SurfaceTonal)
                                    .border(1.dp, WordwayColors.BorderTonal, CircleShape),
                            contentAlignment = Alignment.Center,
                        ) {
                            WordwayText(
                                text = section.number.toString(),
                                style = WordwayDesign.typography.labelNav.copy(fontFeatureSettings = "tnum"),
                                fontWeight = FontWeight.Bold,
                                color = WordwayColors.ActionOrangeInk,
                            )
                        }
                        WordwayText(
                            text = section.title,
                            style = WordwayDesign.typography.titleMedium,
                            color = WordwayColors.InkPrimary,
                        )
                    }

                    section.items.forEach { noticeItem ->
                        OssNoticeItemCard(
                            item = noticeItem,
                            onOpenUrl = ::openExternalUrl,
                        )
                    }

                    section.summaryParagraphs.forEach { paragraph ->
                        WordwayText(
                            text = paragraph,
                            style = WordwayDesign.typography.bodySmall,
                            color = WordwayColors.InkSecondary,
                        )
                    }

                    if (section.urls.isNotEmpty()) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            section.urls.forEach { url ->
                                WordwayGhostButton(
                                    text = formatUrlLabel(url),
                                    icon = WordwayIconGlyph.FORWARD,
                                    onClick = { openExternalUrl(url) },
                                )
                            }
                        }
                    }
                }
            }

            WordwayDivider()
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 44.dp)
                        .clickable { showRawOssNotice = !showRawOssNotice },
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                WordwayText(
                    text = "Văn bản pháp lý gốc",
                    style = WordwayDesign.typography.titleSmall,
                    color = WordwayColors.InkSecondary,
                )
                WordwayIcon(
                    glyph = if (showRawOssNotice) WordwayIconGlyph.CHEVRON_UP else WordwayIconGlyph.CHEVRON_DOWN,
                    tint = WordwayColors.InkSecondary,
                    modifier = Modifier.size(18.dp),
                )
            }
            if (showRawOssNotice) {
                Box(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(WordwayColors.CanvasCream)
                            .border(1.dp, WordwayColors.BorderCrisp, RoundedCornerShape(14.dp))
                            .padding(12.dp),
                ) {
                    WordwayText(
                        text = ossNoticeText,
                        style = WordwayDesign.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        color = WordwayColors.InkSecondary,
                    )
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
private fun SettingsSelectRow(
    label: String,
    value: String,
    enabled: Boolean = true,
    tabularNums: Boolean = false,
    onClick: () -> Unit,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clip(RoundedCornerShape(12.dp))
                .clickable(enabled = enabled, onClick = onClick)
                .padding(horizontal = 2.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        WordwayText(
            text = label,
            style = WordwayDesign.typography.bodyMedium,
            color = WordwayColors.InkPrimary,
            modifier = Modifier.weight(1f).padding(end = 12.dp),
        )
        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            WordwayText(
                text = value,
                style =
                    if (tabularNums) {
                        WordwayDesign.typography.labelChip.copy(fontFeatureSettings = "tnum")
                    } else {
                        WordwayDesign.typography.labelChip
                    },
                color = if (enabled) WordwayColors.ActionOrangeInk else WordwayColors.InkSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (enabled) {
                WordwayIcon(
                    glyph = WordwayIconGlyph.FORWARD,
                    tint = WordwayColors.InkTertiary,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}

@Composable
private fun SettingsPickerOptionRow(
    title: String,
    subtitle: String? = null,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(16.dp)
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp)
                .clip(shape)
                .background(if (selected) WordwayColors.HeroMintBg else WordwayColors.CanvasCream)
                .border(
                    width = if (selected) 1.8.dp else 1.2.dp,
                    color = if (selected) WordwayColors.ActionGreenPrimary else WordwayColors.BorderCrisp,
                    shape = shape,
                ).clickable(onClick = onClick)
                .padding(horizontal = 14.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier.weight(1f).padding(end = 10.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            WordwayText(
                text = title,
                style = WordwayDesign.typography.titleSmall,
                color = if (selected) WordwayColors.PamGoodInk else WordwayColors.InkPrimary,
            )
            if (!subtitle.isNullOrBlank()) {
                WordwayText(
                    text = subtitle,
                    style = WordwayDesign.typography.bodySmall,
                    color = WordwayColors.InkSecondary,
                )
            }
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OssNoticeItemCard(
    item: ThirdPartyNoticeItem,
    onOpenUrl: (String) -> Unit,
) {
    val (badgeBg, badgeInk) = licenseBadgeColors(item.badge)
    val shape = RoundedCornerShape(16.dp)
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(WordwayColors.CanvasCream)
                .border(1.2.dp, WordwayColors.BorderCrisp, shape)
                .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Top,
        ) {
            WordwayText(
                text = item.name,
                style = WordwayDesign.typography.titleSmall,
                color = WordwayColors.InkPrimary,
                modifier = Modifier.weight(1f).padding(end = 8.dp),
            )
            item.licenseLabel?.let { label ->
                WordwayPillTag(
                    text = label,
                    background = badgeBg,
                    contentColor = badgeInk,
                    borderColor = null,
                )
            }
        }
        item.subtitle?.let { sub ->
            WordwayText(
                text = sub,
                style = WordwayDesign.typography.bodySmall,
                color = WordwayColors.InkSecondary,
            )
        }
        item.copyright?.let { copy ->
            WordwayText(
                text = copy,
                style = WordwayDesign.typography.labelNav,
                color = WordwayColors.InkTertiary,
            )
        }
        if (item.urls.isNotEmpty()) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                item.urls.forEach { url ->
                    WordwayGhostButton(
                        text = formatUrlLabel(url),
                        icon = WordwayIconGlyph.FORWARD,
                        onClick = { onOpenUrl(url) },
                    )
                }
            }
        }
    }
}

private fun licenseBadgeColors(badge: ThirdPartyLicenseBadge): Pair<Color, Color> =
    when (badge) {
        ThirdPartyLicenseBadge.APACHE_2 -> WordwayColors.ActionGreenSoft to WordwayColors.PamGoodInk
        ThirdPartyLicenseBadge.MIT -> WordwayColors.SurfaceTonal to WordwayColors.ActionOrangeInk
        ThirdPartyLicenseBadge.OPEN_RAIL_M -> WordwayColors.SunGoldSoft to WordwayColors.InkWarmBrown
        ThirdPartyLicenseBadge.SIL_OFL -> WordwayColors.HeroPeachBg to WordwayColors.ActionOrangePrimary
        ThirdPartyLicenseBadge.PROPRIETARY -> WordwayColors.SurfaceMuted to WordwayColors.InkSecondary
        ThirdPartyLicenseBadge.OTHER -> WordwayColors.SurfaceElevated to WordwayColors.InkSecondary
    }

private fun formatUrlLabel(url: String): String {
    val clean = url.removePrefix("https://").removePrefix("http://").removeSuffix("/")
    return if (clean.length > 36) clean.take(33) + "..." else clean
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OfflineModelPackRowCard(
    item: ModelPackItemUi,
    isRecommended: Boolean,
    isPreferredTts: Boolean,
    allowCellularDownload: Boolean,
    isTestingTts: Boolean = false,
    isSynthesizingTts: Boolean = false,
    onTestSpeak: (() -> Unit)? = null,
    onDownload: () -> Unit,
    onPause: () -> Unit,
    onActivate: () -> Unit,
    onRemove: () -> Unit,
) {
    val desc = item.descriptor
    val sizeLabel = WordwayDisplayLabels.formatBytesVi(desc.sizeBytes)
    val stage = item.stage
    val isSpeechPack = ModelPackCatalog.isSpeechPack(desc)
    val friendlyTitle = WordwayDisplayLabels.offlinePackFriendlyTitleVi(desc.id)
    val metaLine = if (isRecommended) "$sizeLabel · Khuyên dùng cho máy này" else sizeLabel

    val statusBadge: Triple<String, Color, Color>? =
        when (stage) {
            is PackStage.Installed -> {
                val activeInRole =
                    (desc.tier == ModelPackTier.CORE_OFFLINE && item.isActiveCore) ||
                        (desc.packRole == ModelPackRole.SPEECH_TTS && isPreferredTts)
                val label =
                    when {
                        activeInRole -> "Đang dùng"
                        desc.packRole == ModelPackRole.SPEECH_ASR -> "Sẵn sàng"
                        else -> "Đã cài"
                    }
                Triple(label, WordwayColors.ActionGreenSoft, WordwayColors.PamGoodInk)
            }
            is PackStage.Downloading ->
                Triple("${item.percent}%", WordwayColors.SurfaceTonal, WordwayColors.ActionOrangeInk)
            is PackStage.Verifying ->
                Triple("Đang kiểm tra", WordwayColors.HeroMintBg, WordwayColors.PamGoodInk)
            is PackStage.Paused ->
                Triple("Tạm dừng", WordwayColors.SurfaceElevated, WordwayColors.InkSecondary)
            is PackStage.Failed ->
                Triple("Lỗi tải", WordwayColors.DangerSoft, WordwayColors.DangerInk)
            is PackStage.MirrorUnavailable ->
                Triple("Chưa khả dụng", WordwayColors.SurfaceElevated, WordwayColors.InkSecondary)
            PackStage.NotDownloaded -> null
        }

    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .background(WordwayColors.CanvasCream)
                .border(
                    width = if (isRecommended) 1.6.dp else 1.2.dp,
                    color = if (isRecommended) WordwayColors.BrandTangerine else WordwayColors.BorderCrisp,
                    shape = RoundedCornerShape(18.dp),
                ).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = Modifier.weight(1f).padding(end = 8.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                WordwayText(
                    text = friendlyTitle,
                    style = WordwayDesign.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                WordwayText(
                    text = metaLine,
                    style = WordwayDesign.typography.labelNav.copy(fontFeatureSettings = "tnum"),
                    color = if (isRecommended) WordwayColors.PamGoodInk else WordwayColors.InkSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            statusBadge?.let { (badgeText, badgeBg, badgeInk) ->
                WordwayPillTag(
                    text = badgeText,
                    background = badgeBg,
                    contentColor = badgeInk,
                    borderColor = null,
                    tabularNums = stage is PackStage.Downloading,
                )
            }
        }

        when (stage) {
            is PackStage.Downloading -> {
                val downloadedLabel = WordwayDisplayLabels.formatBytesVi(item.downloadedBytes)
                val totalLabel = WordwayDisplayLabels.formatBytesVi(item.totalBytes)
                val statusTail =
                    WordwayUiTextFormatters.formatPackDownloadStatusVi(
                        statusDetailVi = stage.statusDetailVi ?: item.statusDetailVi,
                        speedBytesPerSec = stage.speedBytesPerSec,
                        etaSeconds = stage.etaSeconds,
                    )
                WordwayProgressBar(
                    progress = item.progressFraction,
                    fillColor = WordwayColors.BrandTangerine,
                )
                WordwayText(
                    text = "$downloadedLabel / $totalLabel · $statusTail",
                    style = WordwayDesign.typography.labelChip.copy(fontFeatureSettings = "tnum"),
                    color = WordwayColors.InkSecondary,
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
                    style = WordwayDesign.typography.labelChip.copy(fontFeatureSettings = "tnum"),
                    color = WordwayColors.PamGoodInk,
                )
            }
            is PackStage.Paused -> {
                WordwayProgressBar(
                    progress = item.progressFraction,
                    fillColor = WordwayColors.BrandTangerine,
                )
                WordwayText(
                    text =
                        "${item.percent}% · Đã lưu " +
                            "${WordwayDisplayLabels.formatBytesVi(item.downloadedBytes)} / " +
                            WordwayDisplayLabels.formatBytesVi(item.totalBytes),
                    style = WordwayDesign.typography.labelChip.copy(fontFeatureSettings = "tnum"),
                    color = WordwayColors.InkSecondary,
                )
            }
            is PackStage.Failed -> {
                PackNoticeBox(
                    text = item.errorMessageVi ?: stage.messageVi,
                    isError = true,
                )
            }
            is PackStage.MirrorUnavailable -> {
                PackNoticeBox(
                    text = stage.noticeVi,
                    isError = false,
                )
            }
            is PackStage.Installed,
            PackStage.NotDownloaded,
            -> Unit
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            when (stage) {
                is PackStage.Downloading,
                is PackStage.Verifying,
                -> {
                    WordwaySecondaryButton(
                        text = "Tạm dừng",
                        compact = true,
                        modifier = Modifier.weight(1f),
                        onClick = onPause,
                    )
                }
                is PackStage.Paused -> {
                    WordwayPrimaryButton(
                        text = "Tiếp tục tải",
                        tone = WordwayButtonTone.TANGERINE,
                        compact = true,
                        modifier = Modifier.weight(1f),
                        onClick = onDownload,
                    )
                    WordwayGhostButton(
                        text = "Hủy",
                        isDanger = true,
                        onClick = onRemove,
                    )
                }
                is PackStage.Installed -> {
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        itemVerticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (desc.tier == ModelPackTier.CORE_OFFLINE && !item.isActiveCore) {
                            WordwayPrimaryButton(
                                text = "Kích hoạt",
                                tone = WordwayButtonTone.SUCCESS,
                                compact = true,
                                onClick = onActivate,
                            )
                        } else if (desc.packRole == ModelPackRole.SPEECH_TTS) {
                            if (!isPreferredTts) {
                                WordwayPrimaryButton(
                                    text = "Chọn dùng",
                                    tone = WordwayButtonTone.SUCCESS,
                                    compact = true,
                                    onClick = onActivate,
                                )
                            }
                            if (onTestSpeak != null) {
                                val speakCta =
                                    when {
                                        isSynthesizingTts -> "Đang xử lý..."
                                        isTestingTts -> "Đang phát..."
                                        else -> "Nghe thử"
                                    }
                                WordwaySecondaryButton(
                                    text = speakCta,
                                    icon = WordwayIconGlyph.SPEAKER,
                                    compact = true,
                                    enabled = !isTestingTts,
                                    onClick = onTestSpeak,
                                )
                            }
                        }
                        WordwayGhostButton(
                            text = "Gỡ gói",
                            icon = WordwayIconGlyph.TRASH,
                            isDanger = true,
                            onClick = onRemove,
                        )
                    }
                }
                is PackStage.Failed -> {
                    WordwayPrimaryButton(
                        text = "Thử tải lại",
                        tone = WordwayButtonTone.TANGERINE,
                        compact = true,
                        modifier = Modifier.weight(1f),
                        onClick = onDownload,
                    )
                }
                is PackStage.MirrorUnavailable -> {
                    WordwaySecondaryButton(
                        text = "Chưa khả dụng",
                        compact = true,
                        enabled = false,
                        modifier = Modifier.weight(1f),
                        onClick = {},
                    )
                }
                PackStage.NotDownloaded -> {
                    val downloadCtaLabel =
                        when {
                            isSpeechPack && !desc.requiresCustomMirror -> "Tải xuống"
                            allowCellularDownload -> "Tải xuống"
                            else -> "Tải qua Wi-Fi"
                        }
                    WordwayPrimaryButton(
                        text = downloadCtaLabel,
                        tone = WordwayButtonTone.TANGERINE,
                        compact = true,
                        modifier = Modifier.weight(1f),
                        onClick = onDownload,
                    )
                }
            }
        }
    }
}

@Composable
private fun PermissionStatusRow(
    label: String,
    onRequest: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 44.dp)
                .clickable(onClick = onOpenSettings),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            WordwayText(
                text = label,
                style = WordwayDesign.typography.bodyMedium,
            )
            WordwayText(
                text = "Chưa cấp quyền",
                style = WordwayDesign.typography.labelNav,
                color = WordwayColors.ActionOrangeInk,
            )
        }
        WordwayTonalChip(
            text = "Cấp quyền",
            selected = true,
            onClick = onRequest,
        )
    }
}

@Composable
private fun PackNoticeBox(
    text: String,
    isError: Boolean,
) {
    Box(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(if (isError) WordwayColors.DangerSoft else WordwayColors.SurfaceTonal)
                .border(
                    width = 1.dp,
                    color =
                        if (isError) {
                            WordwayColors.DangerInk.copy(alpha = 0.25f)
                        } else {
                            WordwayColors.BorderTonal
                        },
                    shape = RoundedCornerShape(12.dp),
                ).padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        WordwayText(
            text = text,
            style = WordwayDesign.typography.bodySmall,
            color = if (isError) WordwayColors.DangerInk else WordwayColors.ActionOrangeInk,
        )
    }
}

@Composable
internal fun ModelPackPromptDialog(
    prompt: PackPrompt?,
    onResolve: (PackPromptChoice) -> Unit,
) {
    when (prompt) {
        null -> Unit
        is PackPrompt.WifiRequired -> {
            val remainingLabel = WordwayDisplayLabels.formatBytesVi(prompt.remainingBytes)
            WordwayDialog(
                title = "Chưa kết nối Wi-Fi",
                onDismissRequest = { onResolve(PackPromptChoice.DISMISS) },
                confirmText = "Tải bằng 4G/5G",
                confirmTone = WordwayButtonTone.BURNT_ORANGE,
                onConfirm = { onResolve(PackPromptChoice.ALLOW_CELLULAR_AND_RETRY) },
                dismissText = "Để sau",
                onDismissAction = { onResolve(PackPromptChoice.DISMISS) },
                headerTint = WordwayColors.HeroPeachBg,
            ) {
                WordwayText(
                    text = prompt.messageVi,
                    style = WordwayDesign.typography.bodyMedium,
                    color = WordwayColors.InkPrimary,
                )
                val friendlyPackName = WordwayDisplayLabels.offlinePackFriendlyTitleVi(prompt.packId)
                WordwayText(
                    text = "$friendlyPackName còn cần tải khoảng $remainingLabel.",
                    style = WordwayDesign.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                    color = WordwayColors.InkSecondary,
                )
            }
        }
        is PackPrompt.InsufficientStorage -> {
            val requiredLabel = WordwayDisplayLabels.formatBytesVi(prompt.requiredBytes)
            val availableLabel = WordwayDisplayLabels.formatBytesVi(prompt.availableBytes)
            WordwayDialog(
                title = "Bộ nhớ trống chưa đủ",
                onDismissRequest = { onResolve(PackPromptChoice.DISMISS) },
                confirmText = "Đã hiểu",
                confirmTone = WordwayButtonTone.TANGERINE,
                onConfirm = { onResolve(PackPromptChoice.DISMISS) },
                dismissText = null,
                onDismissAction = null,
                headerTint = WordwayColors.HeroPeachBg,
            ) {
                WordwayText(
                    text = prompt.messageVi,
                    style = WordwayDesign.typography.bodyMedium,
                    color = WordwayColors.InkPrimary,
                )
                val friendlyPackName = WordwayDisplayLabels.offlinePackFriendlyTitleVi(prompt.packId)
                WordwayText(
                    text =
                        "$friendlyPackName cần $requiredLabel, " +
                            "hiện thiết bị còn $availableLabel trống.",
                    style = WordwayDesign.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                    color = WordwayColors.InkSecondary,
                )
            }
        }
    }
}

@Composable
private fun LegalLinkRow(
    text: String,
    onClick: () -> Unit,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 44.dp)
                .clip(RoundedCornerShape(12.dp))
                .clickable(onClick = onClick)
                .padding(horizontal = 4.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        WordwayText(
            text = text,
            style = WordwayDesign.typography.labelButton,
            color = WordwayColors.ActionOrangePrimary,
            modifier = Modifier.weight(1f),
        )
        WordwayIcon(
            glyph = WordwayIconGlyph.FORWARD,
            tint = WordwayColors.ActionOrangePrimary,
            modifier = Modifier.size(16.dp),
        )
    }
}

@Composable
private fun ToggleRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        WordwayText(
            text = label,
            style = WordwayDesign.typography.bodyMedium,
            modifier = Modifier.weight(1f),
        )
        WordwayToggle(checked = checked, onCheckedChange = onCheckedChange)
    }
}
