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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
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
    val isCloudActive = isCloudConfigured && learnerState.processingMode == ProcessingMode.CLOUD
    val processingValueLabel =
        if (isCloudActive) {
            "AI đám mây (Cloud)"
        } else {
            "AI ngoại tuyến (Local)"
        }
    val recommendedCoreId = learnerState.recommendedOfflinePackId
    val orderedCoreItems =
        remember(modelPacksState.visibleV1Items, recommendedCoreId) {
            val recommended = modelPacksState.visibleV1Items.filter { it.descriptor.id == recommendedCoreId }
            val others = modelPacksState.visibleV1Items.filter { it.descriptor.id != recommendedCoreId }
            recommended + others
        }
    val onboardingSpeechIds =
        remember(activeLanguage) {
            core.modelPacks.onboardingSpeechPackIds(activeLanguage).toSet()
        }
    val ttsPackItems =
        remember(modelPacksState.speechPackItems, onboardingSpeechIds) {
            val allTts = modelPacksState.speechPackItems.filter { it.descriptor.packRole == ModelPackRole.SPEECH_TTS }
            val preferred = allTts.filter { it.descriptor.id in onboardingSpeechIds }
            val rest = allTts.filter { it.descriptor.id !in onboardingSpeechIds }
            preferred + rest
        }
    val asrPackItems =
        remember(modelPacksState.speechPackItems, onboardingSpeechIds) {
            val allAsr = modelPacksState.speechPackItems.filter { it.descriptor.packRole == ModelPackRole.SPEECH_ASR }
            val preferred = allAsr.filter { it.descriptor.id in onboardingSpeechIds }
            val rest = allAsr.filter { it.descriptor.id !in onboardingSpeechIds }
            preferred + rest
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
                    WordwayText(
                        text = "Học tập",
                        style = WordwayDesign.typography.titleLarge,
                    )
                    SettingsSelectRow(
                        label = "Ngôn ngữ đang học",
                        subtitle = "Ngôn ngữ gốc: Tiếng Việt",
                        value = WordwayDisplayLabels.targetLanguageNameVi(activeLanguage),
                        valueLeading = {
                            WordwayLanguageFlagIcon(
                                language = activeLanguage,
                                modifier = Modifier.size(width = 24.dp, height = 16.dp),
                            )
                        },
                        onClick = {
                            playTapFeedback()
                            activePicker = SettingsPickerKind.LANGUAGE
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

            // Group 3: AI & Gói ngoại tuyến (tách thẻ Trợ lý AI / TTS / ASR gọn giống Onboarding)
            item {
                WordwayCard(cornerRadius = 20.dp, contentPadding = PaddingValues(16.dp)) {
                    WordwayText(
                        text = "AI & Gói ngoại tuyến",
                        style = WordwayDesign.typography.titleLarge,
                    )
                    SettingsSelectRow(
                        label = "Chế độ xử lý",
                        value = processingValueLabel,
                        valueLeading = {
                            Box(
                                modifier =
                                    Modifier
                                        .size(8.dp)
                                        .clip(CircleShape)
                                        .background(
                                            if (isCloudActive) {
                                                WordwayColors.BrandTangerine
                                            } else {
                                                WordwayColors.ActionGreenPrimary
                                            },
                                        ),
                            )
                        },
                        enabled = isCloudConfigured,
                        onClick = {
                            playTapFeedback()
                            activePicker = SettingsPickerKind.PROCESSING
                        },
                    )
                    WordwayDivider()
                    ToggleRow(
                        label = "Cho phép tải gói bằng 4G/5G",
                        checked = modelPacksState.allowCellularDownload,
                        onCheckedChange = { core.modelPacks.setAllowCellularDownload(it) },
                    )
                }
            }

            if (orderedCoreItems.isNotEmpty()) {
                val hasInstalledCore = orderedCoreItems.any { it.stage is PackStage.Installed }
                val isDownloadingCore =
                    orderedCoreItems.any {
                        it.stage is PackStage.Downloading || it.stage is PackStage.Verifying
                    }
                val coreBadgeText =
                    when {
                        hasInstalledCore -> "Đã cài"
                        isDownloadingCore -> "Đang tải"
                        isCloudActive -> "Tùy chọn"
                        else -> "Trên máy"
                    }
                val coreBadgeBg =
                    when {
                        hasInstalledCore -> WordwayColors.ActionGreenSoft
                        isDownloadingCore -> WordwayColors.HeroPeachBg
                        isCloudActive -> WordwayColors.SurfaceTonal
                        else -> WordwayColors.ActionGreenSoft
                    }
                val coreBadgeInk =
                    when {
                        hasInstalledCore -> WordwayColors.PamGoodInk
                        isDownloadingCore -> WordwayColors.ActionOrangeInk
                        isCloudActive -> WordwayColors.InkSecondary
                        else -> WordwayColors.PamGoodInk
                    }
                item {
                    SettingsModelCategoryCard(
                        title = "Trợ lý AI",
                        badgeText = coreBadgeText,
                        badgeBg = coreBadgeBg,
                        badgeInk = coreBadgeInk,
                    ) {
                        orderedCoreItems.forEach { packItem ->
                            WordwayDivider()
                            OfflineModelPackRowCard(
                                item = packItem,
                                recommendedLabel =
                                    if (packItem.descriptor.id == recommendedCoreId) {
                                        "Khuyên dùng cho máy này"
                                    } else {
                                        null
                                    },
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
            }

            @Composable
            fun renderSettingsSpeechRow(
                speechItem: ModelPackItemUi,
                recommendedLabel: String?,
            ) {
                val isTtsPack = speechItem.descriptor.packRole == ModelPackRole.SPEECH_TTS
                OfflineModelPackRowCard(
                    item = speechItem,
                    recommendedLabel = recommendedLabel,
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
                val isDownloadingTts =
                    ttsPackItems.any {
                        it.stage is PackStage.Downloading || it.stage is PackStage.Verifying
                    }
                item {
                    SettingsModelCategoryCard(
                        title = "Giọng đọc (TTS)",
                        badgeText =
                            when {
                                hasInstalledTts -> "Đã cài"
                                isDownloadingTts -> "Đang tải"
                                else -> "Cần tải trước"
                            },
                        badgeBg =
                            when {
                                hasInstalledTts -> WordwayColors.ActionGreenSoft
                                isDownloadingTts -> WordwayColors.HeroPeachBg
                                else -> WordwayColors.SurfaceWarmActive
                            },
                        badgeInk = if (hasInstalledTts) WordwayColors.PamGoodInk else WordwayColors.ActionOrangeInk,
                    ) {
                        val recommendedTtsId =
                            if (ttsPackItems.size > 1) ttsPackItems.firstOrNull()?.descriptor?.id else null
                        ttsPackItems.forEach { speechItem ->
                            WordwayDivider()
                            renderSettingsSpeechRow(
                                speechItem = speechItem,
                                recommendedLabel =
                                    if (speechItem.descriptor.id == recommendedTtsId) "Khuyên dùng" else null,
                            )
                        }
                    }
                }
            }

            if (asrPackItems.isNotEmpty()) {
                val hasInstalledAsr = asrPackItems.any { it.stage is PackStage.Installed }
                val isDownloadingAsr =
                    asrPackItems.any {
                        it.stage is PackStage.Downloading || it.stage is PackStage.Verifying
                    }
                item {
                    SettingsModelCategoryCard(
                        title = "Nhận diện giọng nói (ASR)",
                        badgeText =
                            when {
                                hasInstalledAsr -> "Đã cài"
                                isDownloadingAsr -> "Đang tải"
                                else -> "Cần tải trước"
                            },
                        badgeBg =
                            when {
                                hasInstalledAsr -> WordwayColors.ActionGreenSoft
                                isDownloadingAsr -> WordwayColors.HeroPeachBg
                                else -> WordwayColors.SurfaceWarmActive
                            },
                        badgeInk = if (hasInstalledAsr) WordwayColors.PamGoodInk else WordwayColors.ActionOrangeInk,
                    ) {
                        val recommendedAsrId =
                            if (asrPackItems.size > 1) asrPackItems.firstOrNull()?.descriptor?.id else null
                        asrPackItems.forEach { speechItem ->
                            WordwayDivider()
                            renderSettingsSpeechRow(
                                speechItem = speechItem,
                                recommendedLabel =
                                    if (speechItem.descriptor.id == recommendedAsrId) "Khuyên dùng" else null,
                            )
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
                                    "RAM ${caps.totalRamMb} MB, trống ${caps.freeStorageMb} MB, " +
                                        if (caps.hasNpuOrNeuralEngine) "có tăng tốc phần cứng" else "CPU chuẩn",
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
                                    "Lần đo gần nhất: ${lastBench.ttftMs} ms, " +
                                        "${String.format(Locale.US, "%.1f", lastBench.decodeTokensPerSec)} tok/s, " +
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
                            text = "Giọng đọc gần nhất: $ttsEngineLabel\nNhận giọng gần nhất: $asrEngineLabel",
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
                    SettingsPickerOptionRow(
                        title = WordwayDisplayLabels.targetLanguageNameVi(lang),
                        leadingContent = {
                            WordwayLanguageFlagIcon(
                                language = lang,
                                modifier = Modifier.size(width = 30.dp, height = 21.dp),
                            )
                        },
                        selected = activeTrack?.targetLanguage == lang,
                        onClick = {
                            playTapFeedback()
                            ttsOrchestrator.stop()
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
                    subtitle = "Nhanh hơn khi có mạng, không lưu ảnh sau xử lý",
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
    subtitle: String? = null,
    valueLeading: (@Composable () -> Unit)? = null,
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
        Column(
            modifier = Modifier.weight(1f).padding(end = 12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            WordwayText(
                text = label,
                style = WordwayDesign.typography.bodyMedium,
                color = WordwayColors.InkPrimary,
            )
            if (!subtitle.isNullOrBlank()) {
                WordwayText(
                    text = subtitle,
                    style = WordwayDesign.typography.labelNav,
                    color = WordwayColors.InkSecondary,
                )
            }
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            valueLeading?.invoke()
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
                    glyph = WordwayIconGlyph.CHEVRON_RIGHT,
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
    leadingContent: (@Composable () -> Unit)? = null,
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
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        leadingContent?.invoke()
        Column(
            modifier = Modifier.weight(1f),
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

@Composable
private fun SettingsModelCategoryCard(
    title: String,
    badgeText: String,
    badgeBg: Color,
    badgeInk: Color,
    content: @Composable () -> Unit,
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
        content()
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OfflineModelPackRowCard(
    item: ModelPackItemUi,
    recommendedLabel: String?,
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
    val isRecommended = !recommendedLabel.isNullOrBlank()
    val metaLine = if (isRecommended) "$sizeLabel — $recommendedLabel" else sizeLabel

    Column(
        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                WordwayText(
                    text = friendlyTitle,
                    style = WordwayDesign.typography.titleSmall,
                    color = WordwayColors.InkPrimary,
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
            when (stage) {
                is PackStage.Installed -> {
                    val activeInRole =
                        (desc.tier == ModelPackTier.CORE_OFFLINE && item.isActiveCore) ||
                            (desc.packRole == ModelPackRole.SPEECH_TTS && isPreferredTts)
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (activeInRole) {
                            Box(
                                modifier =
                                    Modifier
                                        .size(26.dp)
                                        .clip(CircleShape)
                                        .background(WordwayColors.ActionGreenSoft)
                                        .border(
                                            1.2.dp,
                                            WordwayColors.ActionGreenPrimary.copy(alpha = 0.55f),
                                            CircleShape,
                                        ).semantics { contentDescription = "Đang dùng" },
                                contentAlignment = Alignment.Center,
                            ) {
                                WordwayIcon(
                                    glyph = WordwayIconGlyph.CHECK,
                                    tint = WordwayColors.PamGoodInk,
                                    modifier = Modifier.size(14.dp),
                                    strokeWidth = 2.6.dp,
                                )
                            }
                        }
                        PackActionIconButton(
                            glyph = WordwayIconGlyph.TRASH,
                            tint = WordwayColors.DangerInk,
                            bg = WordwayColors.DangerSoft,
                            border = WordwayColors.DangerPrimary.copy(alpha = 0.55f),
                            contentDescription = "Gỡ gói",
                            onClick = onRemove,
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
                        contentDescription = "Tạm dừng",
                        onClick = onPause,
                    )
                }
                is PackStage.Paused -> {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        PackActionIconButton(
                            glyph = WordwayIconGlyph.DOWNLOAD,
                            tint = WordwayColors.ActionOrangePrimary,
                            bg = WordwayColors.HeroPeachBg,
                            border = WordwayColors.ActionOrangePrimary,
                            contentDescription = "Tiếp tục tải",
                            onClick = onDownload,
                        )
                        PackActionIconButton(
                            glyph = WordwayIconGlyph.TRASH,
                            tint = WordwayColors.DangerInk,
                            bg = WordwayColors.DangerSoft,
                            border = WordwayColors.DangerPrimary.copy(alpha = 0.55f),
                            contentDescription = "Hủy tải",
                            onClick = onRemove,
                        )
                    }
                }
                PackStage.NotDownloaded -> {
                    val downloadDesc =
                        when {
                            isSpeechPack && !desc.requiresCustomMirror -> "Tải xuống"
                            allowCellularDownload -> "Tải xuống"
                            else -> "Tải qua Wi-Fi"
                        }
                    PackActionIconButton(
                        glyph = WordwayIconGlyph.DOWNLOAD,
                        tint = WordwayColors.ActionOrangePrimary,
                        bg = WordwayColors.HeroPeachBg,
                        border = WordwayColors.ActionOrangePrimary,
                        contentDescription = downloadDesc,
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
                    WordwayPillTag(
                        text = "Chưa khả dụng",
                        background = WordwayColors.SurfaceElevated,
                        contentColor = WordwayColors.InkSecondary,
                        borderColor = null,
                    )
                }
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
                    text = "$downloadedLabel / $totalLabel ($statusTail)",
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
                if (item.downloadedBytes > 0L && item.totalBytes > 0L) {
                    WordwayProgressBar(
                        progress = item.progressFraction,
                        fillColor = WordwayColors.BrandTangerine,
                    )
                    WordwayText(
                        text =
                            "Tạm dừng ${item.percent}% (${WordwayDisplayLabels.formatBytesVi(
                                item.downloadedBytes,
                            )} / " +
                                "${WordwayDisplayLabels.formatBytesVi(item.totalBytes)})",
                        style = WordwayDesign.typography.labelNav.copy(fontFeatureSettings = "tnum"),
                        color = WordwayColors.InkSecondary,
                    )
                }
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

        if (stage is PackStage.Installed) {
            val showActivateCore = desc.tier == ModelPackTier.CORE_OFFLINE && !item.isActiveCore
            val showSelectTts = desc.packRole == ModelPackRole.SPEECH_TTS && !isPreferredTts
            val showTestTts = desc.packRole == ModelPackRole.SPEECH_TTS && onTestSpeak != null
            if (showActivateCore || showSelectTts || showTestTts) {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    if (showActivateCore) {
                        WordwayPrimaryButton(
                            text = "Kích hoạt",
                            tone = WordwayButtonTone.SUCCESS,
                            compact = true,
                            onClick = onActivate,
                        )
                    } else if (showSelectTts) {
                        WordwayPrimaryButton(
                            text = "Chọn dùng",
                            tone = WordwayButtonTone.SUCCESS,
                            compact = true,
                            onClick = onActivate,
                        )
                    }
                    if (showTestTts) {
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
                            onClick = onTestSpeak!!,
                        )
                    }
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
            glyph = WordwayIconGlyph.CHEVRON_RIGHT,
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
