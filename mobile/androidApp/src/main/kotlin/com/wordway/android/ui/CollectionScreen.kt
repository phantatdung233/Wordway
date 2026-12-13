package com.wordway.android.ui

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.wordway.android.platform.AndroidBitmapLoader
import com.wordway.android.platform.AndroidMagicTouchStickerProcessor
import com.wordway.android.platform.AndroidPhotoCompressor
import com.wordway.android.platform.MagicTouchStickerCompositor
import com.wordway.android.platform.NormalizedCropRect
import com.wordway.android.platform.WordwayAndroidHaptics
import com.wordway.shared.contracts.Mastery
import com.wordway.shared.core.CardDeleteOutcome
import com.wordway.shared.core.CardMutationOutcome
import com.wordway.shared.core.CardSaveOutcome
import com.wordway.shared.core.LanguageCode
import com.wordway.shared.core.TargetLanguage
import com.wordway.shared.core.Track
import com.wordway.shared.core.WordwayCore
import com.wordway.shared.core.WordwayDisplayLabels
import com.wordway.shared.core.cards.Card
import com.wordway.shared.core.cards.CardCompleteness
import com.wordway.shared.core.cards.CollectionFilter
import com.wordway.shared.core.cards.ManualCardInput
import com.wordway.shared.core.cards.SaveCardOutcome
import com.wordway.shared.core.speech.SoundCue
import com.wordway.shared.core.speech.TtsOrchestrator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

internal object CardPhotoEditPolicy {
    fun canEditExistingCoverPhoto(coverPhotoUri: String?): Boolean {
        val normalized = coverPhotoUri?.trim().orEmpty()
        if (normalized.isEmpty()) return false
        if (normalized.startsWith("demo://", ignoreCase = true)) return false
        if (normalized.startsWith("http://", ignoreCase = true)) return false
        if (normalized.startsWith("https://", ignoreCase = true)) return false
        return true
    }

    fun resolveEditableSourcePhotoUri(
        coverPhotoUri: String?,
        allPhotoUris: List<String>,
    ): String? {
        val cover = coverPhotoUri?.trim()?.takeIf { canEditExistingCoverPhoto(it) }
        if (cover != null && !MagicTouchStickerCompositor.isStickerPhotoUri(cover)) {
            return cover
        }
        val nonSticker =
            allPhotoUris
                .asSequence()
                .map { it.trim() }
                .firstOrNull { uri ->
                    canEditExistingCoverPhoto(uri) && !MagicTouchStickerCompositor.isStickerPhotoUri(uri)
                }
        return nonSticker ?: cover
    }
}

private fun launchSpeakTerm(
    scope: CoroutineScope,
    ttsOrchestrator: TtsOrchestrator,
    activeTrack: Track?,
    term: String,
) {
    val lang =
        activeTrack?.targetLanguage?.isoCode?.let {
            LanguageCode.fromIsoCode(it)
        } ?: LanguageCode.EN
    scope.launch { ttsOrchestrator.speakText(term, lang) }
}

@Composable
fun CollectionScreen(
    core: WordwayCore,
    ttsOrchestrator: TtsOrchestrator,
    photoCompressor: AndroidPhotoCompressor,
    stickerProcessor: AndroidMagicTouchStickerProcessor,
    pendingCreateCard: Boolean = false,
    onConsumePendingCreateCard: () -> Unit = {},
    onShareCardToFriends: ((String) -> Unit)? = null,
    onOpenCamera: () -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val view = LocalView.current
    val toast = LocalWordwayToast.current
    val learnerState by core.learner.state.collectAsState()
    val cardsState by core.cards.state.collectAsState()
    val ttsState by ttsOrchestrator.state.collectAsState()
    val activeTargetLang = learnerState.activeTrack?.targetLanguage ?: TargetLanguage.EN
    val hapticsEnabled = learnerState.learner.hapticsEnabled
    var searchQuery by remember { mutableStateOf("") }
    var selectedMastery by remember { mutableStateOf<Mastery?>(null) }
    var onlyIncomplete by remember { mutableStateOf(false) }
    var showManualDialog by remember { mutableStateOf(false) }
    var manualDraftSourcePhotoUri by remember { mutableStateOf<String?>(null) }
    var manualDraftDisplayPhotoUri by remember { mutableStateOf<String?>(null) }
    var isProcessingManualSticker by remember { mutableStateOf(false) }
    var manualDraftCropRect by remember { mutableStateOf(NormalizedCropRect.DEFAULT_CENTER_OBJECT) }
    var showManualCropSheet by remember { mutableStateOf(false) }
    var manualStickerJob by remember { mutableStateOf<Job?>(null) }
    var pendingManualCameraFile by remember { mutableStateOf<File?>(null) }
    var detailCardId by remember { mutableStateOf<String?>(null) }
    var statusNotice by remember { mutableStateOf<String?>(null) }

    fun cleanupManualDraftPhotoAsync(uri: String?) {
        val targetUri = uri?.trim()?.takeIf { it.isNotEmpty() } ?: return
        scope.launch(Dispatchers.IO) {
            photoCompressor.deleteUnreferencedPhoto(targetUri)
            stickerProcessor.deleteUnreferencedSticker(targetUri)
        }
    }

    fun applyManualSourcePhoto(compressedUri: String) {
        manualStickerJob?.cancel()
        manualStickerJob = null
        val oldSource = manualDraftSourcePhotoUri
        val oldDisplay = manualDraftDisplayPhotoUri
        manualDraftSourcePhotoUri = compressedUri
        manualDraftDisplayPhotoUri = compressedUri
        manualDraftCropRect = NormalizedCropRect.DEFAULT_CENTER_OBJECT
        isProcessingManualSticker = true
        if (oldSource != null && oldSource != compressedUri) {
            cleanupManualDraftPhotoAsync(oldSource)
        }
        if (oldDisplay != null && oldDisplay != compressedUri && oldDisplay != oldSource) {
            cleanupManualDraftPhotoAsync(oldDisplay)
        }
        manualStickerJob =
            scope.launch {
                try {
                    val result =
                        stickerProcessor.segmentToSticker(
                            sourceUriString = compressedUri,
                            tapNormalizedX = NormalizedCropRect.DEFAULT_CENTER_OBJECT.centerX,
                            tapNormalizedY = NormalizedCropRect.DEFAULT_CENTER_OBJECT.centerY,
                        )
                    val cutUri = result.stickerUri?.trim()?.takeIf { it.isNotEmpty() }
                    if (cutUri != null && manualDraftSourcePhotoUri == compressedUri) {
                        val previousDisplay = manualDraftDisplayPhotoUri
                        manualDraftDisplayPhotoUri = cutUri
                        if (previousDisplay != null && previousDisplay != compressedUri && previousDisplay != cutUri) {
                            cleanupManualDraftPhotoAsync(previousDisplay)
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Throwable) {
                    // Keep compressed source photo as reliable fallback if cutout fails
                } finally {
                    isProcessingManualSticker = false
                }
            }
    }

    fun dismissManualDialog(cleanupDraftPhoto: Boolean) {
        manualStickerJob?.cancel()
        manualStickerJob = null
        isProcessingManualSticker = false
        showManualCropSheet = false
        val sourceUri = manualDraftSourcePhotoUri
        val displayUri = manualDraftDisplayPhotoUri
        manualDraftSourcePhotoUri = null
        manualDraftDisplayPhotoUri = null
        manualDraftCropRect = NormalizedCropRect.DEFAULT_CENTER_OBJECT
        showManualDialog = false
        if (cleanupDraftPhoto) {
            cleanupManualDraftPhotoAsync(sourceUri)
            if (displayUri != null && displayUri != sourceUri) {
                cleanupManualDraftPhotoAsync(displayUri)
            }
        } else if (sourceUri != null && sourceUri != displayUri) {
            cleanupManualDraftPhotoAsync(sourceUri)
        }
    }

    val manualGalleryLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
            if (uri == null) return@rememberLauncherForActivityResult
            scope.launch {
                val compressedUri =
                    withContext(Dispatchers.IO) {
                        photoCompressor.compressAndStripExif(
                            sourceUri = uri,
                        )
                    }
                if (compressedUri != null) {
                    applyManualSourcePhoto(compressedUri)
                } else {
                    statusNotice = "Không đọc được ảnh đã chọn. Hãy thử ảnh khác."
                }
            }
        }

    val manualCameraLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { captured ->
            val tempFile = pendingManualCameraFile
            pendingManualCameraFile = null
            if (tempFile == null) return@rememberLauncherForActivityResult
            if (!captured || !tempFile.exists() || tempFile.length() == 0L) {
                runCatching { tempFile.delete() }
                return@rememberLauncherForActivityResult
            }
            scope.launch {
                val compressedUri =
                    withContext(Dispatchers.IO) {
                        try {
                            photoCompressor.compressAndStripExif(
                                sourceUri = Uri.fromFile(tempFile),
                            )
                        } finally {
                            runCatching { tempFile.delete() }
                        }
                    }
                if (compressedUri != null) {
                    applyManualSourcePhoto(compressedUri)
                } else {
                    statusNotice = "Không xử lý được ảnh vừa chụp. Hãy thử lại."
                }
            }
        }

    fun launchManualCameraCapture() {
        val captureResult =
            runCatching {
                val capturesDir = File(context.cacheDir, "card_camera_captures").apply { mkdirs() }
                val tempFile = File(capturesDir, "manual-card-${UUID.randomUUID()}.jpg")
                val contentUri =
                    FileProvider.getUriForFile(
                        context,
                        "${context.packageName}.fileprovider",
                        tempFile,
                    )
                pendingManualCameraFile = tempFile
                manualCameraLauncher.launch(contentUri)
            }
        if (captureResult.isFailure) {
            pendingManualCameraFile?.let { runCatching { it.delete() } }
            pendingManualCameraFile = null
            statusNotice = "Không mở được camera trên thiết bị này."
        }
    }

    val manualCameraPermissionLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) {
                launchManualCameraCapture()
            } else {
                statusNotice = "Cần cấp quyền Camera để chụp ảnh cho thẻ mới."
            }
        }

    fun requestManualCameraCapture() {
        val granted =
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        if (granted) {
            launchManualCameraCapture()
        } else {
            manualCameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    LaunchedEffect(pendingCreateCard) {
        if (pendingCreateCard) {
            showManualDialog = true
            onConsumePendingCreateCard()
        }
    }
    LaunchedEffect(statusNotice) {
        val msg = statusNotice ?: return@LaunchedEffect
        val isError = msg.startsWith("Không") || msg.startsWith("Lỗi") || msg.startsWith("Chưa")
        toast.show(
            message = msg,
            kind = if (isError) WordwayToastKind.ERROR else WordwayToastKind.SUCCESS,
        )
        statusNotice = null
    }

    val allTrackCards =
        remember(cardsState.activeTrackId, cardsState.revision) {
            core.cards.collection(CollectionFilter())
        }
    val hasIncompleteCards = remember(allTrackCards) { allTrackCards.any { it.isIncomplete } }

    val filter =
        CollectionFilter(
            mastery = selectedMastery,
            completeness = if (onlyIncomplete) CardCompleteness.INCOMPLETE else null,
        )
    val filteredByFacets =
        remember(cardsState.activeTrackId, cardsState.revision, filter) {
            core.cards.collection(filter)
        }
    val cards =
        remember(filteredByFacets, searchQuery) {
            val q = searchQuery.trim()
            if (q.isEmpty()) {
                filteredByFacets
            } else {
                filteredByFacets.filter { card ->
                    card.term.contains(q, ignoreCase = true) ||
                        card.sense.orEmpty().contains(q, ignoreCase = true) ||
                        card.topic
                            ?.name
                            .orEmpty()
                            .contains(q, ignoreCase = true)
                }
            }
        }
    val cardRows = remember(cards) { cards.chunked(2) }

    Box(modifier = Modifier.fillMaxSize().background(WordwayColors.CanvasCream)) {
        LazyColumn(
            modifier = Modifier.fillMaxSize().imePadding(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (cardsState.savedCardCount == 0) {
                item {
                    WordwayCard(
                        cornerRadius = 22.dp,
                        containerColor = WordwayColors.SurfaceElevated,
                        borderColor = WordwayColors.BorderCrisp,
                        showBottomLip = false,
                        contentPadding = PaddingValues(24.dp),
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            WordwayMascotView(
                                pose = WordwayMascotPose.CARDS,
                                height = 116.dp,
                                animated = true,
                                showShadow = true,
                                showSparkles = false,
                            )
                            WordwayText(
                                text = "Chưa có thẻ từ vựng nào",
                                style = WordwayDesign.typography.headlineSmall,
                                textAlign = TextAlign.Center,
                            )
                            WordwayText(
                                text = "Chụp đồ vật hoặc tự tạo thẻ đầu tiên.",
                                style = WordwayDesign.typography.bodyMedium,
                                color = WordwayColors.InkSecondary,
                                textAlign = TextAlign.Center,
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                WordwayPrimaryButton(
                                    text = "Mở camera",
                                    icon = WordwayIconGlyph.CAMERA,
                                    onClick = onOpenCamera,
                                    tone = WordwayButtonTone.BURNT_ORANGE,
                                    compact = true,
                                    modifier = Modifier.weight(1f),
                                )
                                WordwaySecondaryButton(
                                    text = "Tạo thẻ",
                                    icon = WordwayIconGlyph.PLUS,
                                    onClick = { showManualDialog = true },
                                    compact = true,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }
                }
            } else {
                // Full-width Search and unified segmented mastery filter tray
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        WordwayTextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            label = "",
                            placeholder = "Tìm từ, nghĩa...",
                            leadingIcon = WordwayIconGlyph.SEARCH,
                            onClear = { searchQuery = "" },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        CollectionMasteryFilterBar(
                            selectedMastery = selectedMastery,
                            onlyIncomplete = onlyIncomplete,
                            onSelectAll = {
                                selectedMastery = null
                                onlyIncomplete = false
                            },
                            onSelectMastery = { mastery ->
                                selectedMastery = if (selectedMastery == mastery) null else mastery
                                onlyIncomplete = false
                            },
                        )
                        if (hasIncompleteCards) {
                            val incompleteShape = RoundedCornerShape(12.dp)
                            Row(
                                modifier =
                                    Modifier
                                        .heightIn(min = 34.dp)
                                        .clip(incompleteShape)
                                        .background(
                                            if (onlyIncomplete) {
                                                WordwayColors.HeroPeachBg
                                            } else {
                                                WordwayColors.SurfaceElevated
                                            },
                                        ).border(
                                            width = if (onlyIncomplete) 1.5.dp else 1.dp,
                                            color =
                                                if (onlyIncomplete) {
                                                    WordwayColors.ActionOrangePrimary
                                                } else {
                                                    WordwayColors.BorderCrisp
                                                },
                                            shape = incompleteShape,
                                        ).clickable {
                                            onlyIncomplete = !onlyIncomplete
                                            if (onlyIncomplete) selectedMastery = null
                                        }.padding(horizontal = 12.dp, vertical = 6.dp),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (onlyIncomplete) {
                                    WordwayIcon(
                                        glyph = WordwayIconGlyph.CHECK,
                                        tint = WordwayColors.ActionOrangeInk,
                                        modifier = Modifier.size(13.dp),
                                    )
                                }
                                WordwayText(
                                    text = "Chưa đủ nghĩa",
                                    style = WordwayDesign.typography.labelChip,
                                    fontWeight = if (onlyIncomplete) FontWeight.Bold else FontWeight.Medium,
                                    color =
                                        if (onlyIncomplete) {
                                            WordwayColors.ActionOrangeInk
                                        } else {
                                            WordwayColors.InkSecondary
                                        },
                                )
                            }
                        }
                    }
                }

                if (cards.isEmpty()) {
                    item {
                        WordwayCard(
                            cornerRadius = 22.dp,
                            containerColor = WordwayColors.SurfaceElevated,
                            contentPadding = PaddingValues(20.dp),
                        ) {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                WordwayText(
                                    text = "Không có thẻ khớp bộ lọc",
                                    style = WordwayDesign.typography.titleMedium,
                                    textAlign = TextAlign.Center,
                                )
                                WordwayText(
                                    text = "Thử từ khóa khác hoặc quay lại xem toàn bộ thẻ.",
                                    style = WordwayDesign.typography.bodySmall,
                                    color = WordwayColors.InkSecondary,
                                    textAlign = TextAlign.Center,
                                )
                                WordwaySecondaryButton(
                                    text = "Xem tất cả thẻ",
                                    compact = true,
                                    onClick = {
                                        searchQuery = ""
                                        selectedMastery = null
                                        onlyIncomplete = false
                                    },
                                )
                            }
                        }
                    }
                } else {
                    items(cardRows, key = { row -> row.joinToString(":") { it.id } }) { rowCards ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.Top,
                        ) {
                            rowCards.forEach { card ->
                                val isCardSpeaking =
                                    isTtsUtteranceActive(
                                        ttsState = ttsState,
                                        text = card.term,
                                        language = activeTargetLang.languageCode,
                                    )
                                VocabularyFlashcardTile(
                                    card = card,
                                    isSpeaking = isCardSpeaking,
                                    onOpenDetail = { detailCardId = card.id },
                                    onSpeak = {
                                        launchSpeakTerm(
                                            scope = scope,
                                            ttsOrchestrator = ttsOrchestrator,
                                            activeTrack = learnerState.activeTrack,
                                            term = card.term,
                                        )
                                    },
                                    modifier = Modifier.weight(1f),
                                )
                            }
                            if (rowCards.size == 1) {
                                Spacer(modifier = Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
        }
    }

    CardDetailHost(
        core = core,
        ttsOrchestrator = ttsOrchestrator,
        photoCompressor = photoCompressor,
        stickerProcessor = stickerProcessor,
        cardId = detailCardId,
        onDismiss = { detailCardId = null },
        onShareCardToFriends = onShareCardToFriends,
        onStatusNotice = { notice, _ -> statusNotice = notice },
    )

    if (showManualDialog) {
        var term by remember { mutableStateOf("") }
        var sense by remember { mutableStateOf("") }
        val draftPhoto = manualDraftDisplayPhotoUri
        val canEditManualSticker = manualDraftSourcePhotoUri != null && !isProcessingManualSticker
        WordwayBottomSheet(
            title = "Tạo thẻ mới",
            subtitle = "Thêm từ mới vào Bộ thẻ",
            onDismissRequest = { dismissManualDialog(cleanupDraftPhoto = true) },
            badgePose = WordwayMascotPose.CARDS,
            headerTint = WordwayColors.HeroMintBg,
            footer = {
                WordwayPrimaryButton(
                    text = if (isProcessingManualSticker) "Đang tách nhãn dán..." else "Lưu thẻ",
                    icon = WordwayIconGlyph.CHECK,
                    tone = WordwayButtonTone.SUCCESS,
                    enabled = term.isNotBlank() && sense.isNotBlank() && !isProcessingManualSticker,
                    onClick = {
                        val cleanTerm = term.trim()
                        when (
                            val res =
                                core.cards.createManualCard(
                                    ManualCardInput(
                                        term = cleanTerm,
                                        sense = sense.trim(),
                                        topicName = null,
                                        difficulty = null,
                                        photoUri = draftPhoto,
                                    ),
                                )
                        ) {
                            is CardSaveOutcome.Saved -> {
                                var savedCard: Card? = null
                                when (val outcome = res.outcome) {
                                    is SaveCardOutcome.DuplicateMatch -> {
                                        statusNotice =
                                            "Từ '$cleanTerm' đã có trong Bộ thẻ với nghĩa khác."
                                        dismissManualDialog(cleanupDraftPhoto = true)
                                    }
                                    is SaveCardOutcome.AutoMerged -> {
                                        savedCard = outcome.card
                                        statusNotice = "Đã cập nhật thẻ '$cleanTerm'."
                                        core.playSoundEffect(SoundCue.CARD_SAVED)
                                        WordwayAndroidHaptics.performSuccess(view, hapticsEnabled)
                                        dismissManualDialog(cleanupDraftPhoto = false)
                                    }
                                    is SaveCardOutcome.MergedIntoExisting -> {
                                        savedCard = outcome.card
                                        statusNotice = "Đã cập nhật thẻ '$cleanTerm'."
                                        core.playSoundEffect(SoundCue.CARD_SAVED)
                                        WordwayAndroidHaptics.performSuccess(view, hapticsEnabled)
                                        dismissManualDialog(cleanupDraftPhoto = false)
                                    }
                                    is SaveCardOutcome.Created -> {
                                        savedCard = outcome.card
                                        statusNotice = "Đã thêm thẻ '$cleanTerm'."
                                        core.playSoundEffect(SoundCue.CARD_SAVED)
                                        WordwayAndroidHaptics.performSuccess(view, hapticsEnabled)
                                        dismissManualDialog(cleanupDraftPhoto = false)
                                    }
                                }
                                val targetForTopic = savedCard
                                if (targetForTopic != null && targetForTopic.topic == null) {
                                    scope.launch {
                                        core.cards.autoClassifyCardTopic(targetForTopic.id)
                                    }
                                }
                            }
                            is CardSaveOutcome.Failed -> {
                                statusNotice = res.messageVi
                                dismissManualDialog(cleanupDraftPhoto = true)
                            }
                        }
                    },
                    compact = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
        ) {
            WordwayTextField(
                value = term,
                onValueChange = { term = it },
                label = "Từ vựng",
                placeholder = "Ví dụ: Coffee",
            )
            WordwayTextField(
                value = sense,
                onValueChange = { sense = it },
                label = "Nghĩa tiếng Việt",
                placeholder = "Ví dụ: Cà phê",
            )
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                WordwayText(
                    text = "Ảnh minh họa (tùy chọn)",
                    style = WordwayDesign.typography.labelChip,
                    color = WordwayColors.InkSecondary,
                )
                if (draftPhoto != null) {
                    val photoCardShape = RoundedCornerShape(16.dp)
                    val isStickerDraft = MagicTouchStickerCompositor.isStickerPhotoUri(draftPhoto)
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .clip(photoCardShape)
                                .background(WordwayColors.SurfaceElevated)
                                .border(1.2.dp, WordwayColors.BorderCrisp, photoCardShape)
                                .padding(10.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier =
                                Modifier
                                    .size(72.dp)
                                    .then(
                                        if (canEditManualSticker) {
                                            Modifier.clickable { showManualCropSheet = true }
                                        } else {
                                            Modifier
                                        },
                                    ),
                            contentAlignment = Alignment.Center,
                        ) {
                            WordwayPhotoVisual(
                                photoUri = draftPhoto,
                                label = term.ifBlank { "Ảnh thẻ mới" },
                                modifier = Modifier.size(68.dp),
                                cornerRadius = 14.dp,
                            )
                            if (canEditManualSticker) {
                                Box(
                                    modifier =
                                        Modifier
                                            .align(Alignment.BottomEnd)
                                            .size(24.dp)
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
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            WordwayText(
                                text =
                                    when {
                                        isProcessingManualSticker -> "Đang tách nhãn dán..."
                                        isStickerDraft -> "Đã tạo nhãn dán"
                                        else -> "Đã chọn ảnh"
                                    },
                                style = WordwayDesign.typography.titleSmall,
                                color = WordwayColors.InkPrimary,
                            )
                            if (!isProcessingManualSticker) {
                                WordwayText(
                                    text = "Chạm bút để chỉnh nhãn dán",
                                    style = WordwayDesign.typography.labelNav,
                                    color = WordwayColors.InkSecondary,
                                )
                            }
                        }
                        if (canEditManualSticker) {
                            WordwayIconButton(
                                glyph = WordwayIconGlyph.EDIT,
                                onClick = { showManualCropSheet = true },
                                size = 40.dp,
                                cornerRadius = 12.dp,
                                contentDescription = "Chỉnh nhãn dán vật thể",
                            )
                        }
                        WordwayIconButton(
                            glyph = WordwayIconGlyph.PHOTO,
                            onClick = {
                                manualGalleryLauncher.launch(
                                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                                )
                            },
                            size = 40.dp,
                            cornerRadius = 12.dp,
                            contentDescription = "Đổi ảnh từ thư viện",
                        )
                        WordwayIconButton(
                            glyph = WordwayIconGlyph.TRASH,
                            onClick = {
                                manualStickerJob?.cancel()
                                manualStickerJob = null
                                isProcessingManualSticker = false
                                showManualCropSheet = false
                                val oldSource = manualDraftSourcePhotoUri
                                val oldDisplay = manualDraftDisplayPhotoUri
                                manualDraftSourcePhotoUri = null
                                manualDraftDisplayPhotoUri = null
                                manualDraftCropRect = NormalizedCropRect.DEFAULT_CENTER_OBJECT
                                cleanupManualDraftPhotoAsync(oldSource)
                                if (oldDisplay != null && oldDisplay != oldSource) {
                                    cleanupManualDraftPhotoAsync(oldDisplay)
                                }
                            },
                            size = 40.dp,
                            cornerRadius = 12.dp,
                            contentDescription = "Gỡ ảnh",
                        )
                    }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        WordwaySecondaryButton(
                            text = "Thư viện",
                            icon = WordwayIconGlyph.PHOTO,
                            compact = true,
                            modifier = Modifier.weight(1f),
                            onClick = {
                                manualGalleryLauncher.launch(
                                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                                )
                            },
                        )
                        WordwaySecondaryButton(
                            text = "Chụp ảnh",
                            icon = WordwayIconGlyph.CAMERA,
                            compact = true,
                            modifier = Modifier.weight(1f),
                            onClick = { requestManualCameraCapture() },
                        )
                    }
                }
            }
        }
    }

    val manualSourceForCrop = manualDraftSourcePhotoUri
    if (showManualDialog && showManualCropSheet && manualSourceForCrop != null) {
        WordwayPhotoCropSheet(
            sourcePhotoUri = manualSourceForCrop,
            photoCompressor = photoCompressor,
            initialCrop = manualDraftCropRect,
            stickerProcessor = stickerProcessor,
            onDismiss = { showManualCropSheet = false },
            onCropApplied = { croppedUri, appliedRect ->
                val previousDisplay = manualDraftDisplayPhotoUri
                showManualCropSheet = false
                manualDraftCropRect = appliedRect
                manualDraftDisplayPhotoUri = croppedUri
                core.playSoundEffect(SoundCue.TAP)
                WordwayAndroidHaptics.performTap(view, hapticsEnabled)
                if (previousDisplay != null &&
                    previousDisplay != manualSourceForCrop &&
                    previousDisplay != croppedUri
                ) {
                    cleanupManualDraftPhotoAsync(previousDisplay)
                }
            },
            onStickerApplied = { stickerUri, appliedRect ->
                val previousDisplay = manualDraftDisplayPhotoUri
                showManualCropSheet = false
                manualDraftCropRect = appliedRect
                manualDraftDisplayPhotoUri = stickerUri
                core.playSoundEffect(SoundCue.CARD_SAVED)
                WordwayAndroidHaptics.performSuccess(view, hapticsEnabled)
                if (previousDisplay != null &&
                    previousDisplay != manualSourceForCrop &&
                    previousDisplay != stickerUri
                ) {
                    cleanupManualDraftPhotoAsync(previousDisplay)
                }
            },
        )
    }
}

@Composable
private fun CollectionMasteryFilterBar(
    selectedMastery: Mastery?,
    onlyIncomplete: Boolean,
    onSelectAll: () -> Unit,
    onSelectMastery: (Mastery) -> Unit,
) {
    val trayShape = RoundedCornerShape(14.dp)
    val segmentShape = RoundedCornerShape(10.dp)
    val allSelected = selectedMastery == null && !onlyIncomplete

    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(trayShape)
                .background(WordwayColors.SurfaceTonal)
                .border(1.dp, WordwayColors.BorderCrisp, trayShape)
                .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FilterSegmentTab(
            label = "Tất cả",
            selected = allSelected,
            accentColor = WordwayColors.ActionOrangeInk,
            shape = segmentShape,
            onClick = onSelectAll,
            modifier = Modifier.weight(1f),
        )
        Mastery.entries.forEach { mastery ->
            val labelVi =
                when (mastery) {
                    Mastery.NEW -> "Mới"
                    Mastery.LEARNING -> "Đang học"
                    Mastery.MASTERED -> "Đã nhớ"
                }
            val accentColor =
                if (mastery == Mastery.MASTERED) {
                    WordwayColors.PamGoodInk
                } else {
                    WordwayColors.ActionOrangeInk
                }
            FilterSegmentTab(
                label = labelVi,
                selected = selectedMastery == mastery && !onlyIncomplete,
                accentColor = accentColor,
                shape = segmentShape,
                onClick = { onSelectMastery(mastery) },
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun FilterSegmentTab(
    label: String,
    selected: Boolean,
    accentColor: Color,
    shape: RoundedCornerShape,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier =
            modifier
                .heightIn(min = 36.dp)
                .clip(shape)
                .then(
                    if (selected) {
                        Modifier
                            .background(WordwayColors.SurfaceElevated)
                            .border(1.dp, WordwayColors.BorderCrisp, shape)
                    } else {
                        Modifier
                    },
                ).clickable(onClick = onClick)
                .padding(horizontal = 6.dp, vertical = 7.dp),
        contentAlignment = Alignment.Center,
    ) {
        WordwayText(
            text = label,
            style = WordwayDesign.typography.labelNav,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            color = if (selected) accentColor else WordwayColors.InkSecondary,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun VocabularyFlashcardTile(
    card: Card,
    isSpeaking: Boolean,
    onOpenDetail: () -> Unit,
    onSpeak: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val (masteryLabel, _, masteryInk) = cardMasteryBadge(card)
    val metaLine =
        remember(card.phonetic, card.topic?.name) {
            card.phonetic?.takeIf { it.isNotBlank() }
                ?: card.topic?.name?.takeIf { it.isNotBlank() }
                ?: ""
        }
    val hasPhoto = !card.coverPhoto?.uri.isNullOrBlank()
    val visualShape = RoundedCornerShape(12.dp)

    WordwayCard(
        cornerRadius = 18.dp,
        contentPadding = PaddingValues(10.dp),
        showBottomLip = false,
        modifier = modifier.clickable(onClick = onOpenDetail),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .height(112.dp)
                        .clip(visualShape),
            ) {
                if (hasPhoto) {
                    WordwayPhotoVisual(
                        photoUri = card.coverPhoto?.uri,
                        label = card.term,
                        modifier = Modifier.fillMaxSize(),
                        cornerRadius = 12.dp,
                    )
                } else {
                    val tileBg =
                        if (card.mastery == Mastery.MASTERED) {
                            WordwayColors.ActionGreenSoft
                        } else {
                            WordwayColors.SurfaceTonal
                        }
                    val tileInk =
                        if (card.mastery == Mastery.MASTERED) {
                            WordwayColors.PamGoodInk
                        } else {
                            WordwayColors.ActionOrangeInk
                        }
                    Box(
                        modifier =
                            Modifier
                                .fillMaxSize()
                                .background(tileBg)
                                .border(1.dp, WordwayColors.BorderTonal, visualShape)
                                .padding(horizontal = 10.dp, vertical = 10.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            WordwayText(
                                text = card.term,
                                style = WordwayDesign.typography.titleMedium,
                                fontWeight = FontWeight.ExtraBold,
                                color = tileInk,
                                textAlign = TextAlign.Center,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            card.phonetic?.takeIf { it.isNotBlank() }?.let { phonetic ->
                                WordwayText(
                                    text = phonetic,
                                    style = WordwayDesign.typography.labelNav,
                                    color = tileInk.copy(alpha = 0.78f),
                                    textAlign = TextAlign.Center,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }

                Box(
                    modifier =
                        Modifier
                            .align(Alignment.BottomEnd)
                            .padding(6.dp)
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(
                                if (isSpeaking) {
                                    WordwayColors.BrandTangerine
                                } else {
                                    WordwayColors.SurfaceElevated.copy(alpha = 0.94f)
                                },
                            ).border(
                                width = 1.dp,
                                color =
                                    if (isSpeaking) {
                                        WordwayColors.ActionOrangePrimary
                                    } else {
                                        WordwayColors.BorderCrisp
                                    },
                                shape = CircleShape,
                            ).semantics { contentDescription = "Nghe phát âm ${card.term}" }
                            .clickable(onClick = onSpeak),
                    contentAlignment = Alignment.Center,
                ) {
                    if (isSpeaking) {
                        WordwaySpeakerGlyph(
                            isActive = true,
                            tint = WordwayColors.InkPrimary,
                            iconSize = 17.dp,
                        )
                    } else {
                        WordwayIcon(
                            glyph = WordwayIconGlyph.SPEAKER,
                            tint = WordwayColors.ActionOrangeInk,
                            modifier = Modifier.size(17.dp),
                        )
                    }
                }
            }

            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 2.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                if (hasPhoto) {
                    WordwayText(
                        text = card.term,
                        style = WordwayDesign.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                WordwayText(
                    text = card.sense?.takeIf { it.isNotBlank() } ?: "Chưa có nghĩa",
                    style = if (hasPhoto) WordwayDesign.typography.bodySmall else WordwayDesign.typography.bodyMedium,
                    fontWeight = if (hasPhoto) FontWeight.Normal else FontWeight.SemiBold,
                    color = if (hasPhoto) WordwayColors.InkSecondary else WordwayColors.InkPrimary,
                    maxLines = if (hasPhoto) 1 else 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier =
                                Modifier
                                    .size(6.dp)
                                    .clip(CircleShape)
                                    .background(masteryInk),
                        )
                        WordwayText(
                            text = masteryLabel,
                            style = WordwayDesign.typography.labelNav,
                            fontWeight = FontWeight.SemiBold,
                            color = masteryInk,
                            maxLines = 1,
                        )
                    }
                    val rightMeta =
                        if (hasPhoto) {
                            metaLine
                        } else {
                            card.topic
                                ?.name
                                ?.takeIf { it.isNotBlank() }
                                .orEmpty()
                        }
                    if (rightMeta.isNotEmpty()) {
                        WordwayText(
                            text = rightMeta,
                            style = WordwayDesign.typography.labelNav,
                            color = WordwayColors.InkTertiary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(start = 6.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CardDetailSheet(
    card: Card,
    targetLanguage: TargetLanguage,
    canShareToFriends: Boolean,
    isSpeaking: Boolean,
    onSpeak: () -> Unit,
    isSpeakingExample: Boolean = false,
    onSpeakExample: (() -> Unit)? = null,
    onEditPhoto: () -> Unit,
    onShare: () -> Unit,
    onRequestDelete: () -> Unit,
    onDismiss: () -> Unit,
) {
    val (masteryLabel, masteryBg, masteryInk) = cardMasteryBadge(card)
    val coverPhotoUri = card.coverPhoto?.uri?.takeIf { it.isNotBlank() }
    val hasRealPhoto = coverPhotoUri != null && !coverPhotoUri.startsWith("demo://", ignoreCase = true)
    var showPhotoZoom by remember(card.id) { mutableStateOf(false) }

    WordwayBottomSheet(
        title = "Chi tiết thẻ",
        subtitle = card.topic?.name?.takeIf { it.isNotBlank() },
        headerTint = WordwayColors.HeroPeachBg,
        onDismissRequest = onDismiss,
        footer = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                WordwaySecondaryButton(
                    text = "Xóa thẻ",
                    icon = WordwayIconGlyph.TRASH,
                    lipColor = WordwayColors.DangerPrimary,
                    borderColor = WordwayColors.DangerPrimary.copy(alpha = 0.65f),
                    inkColor = WordwayColors.DangerInk,
                    compact = true,
                    modifier = Modifier.weight(0.85f),
                    onClick = onRequestDelete,
                )
                if (canShareToFriends) {
                    WordwayPrimaryButton(
                        text = "Gửi bạn",
                        icon = WordwayIconGlyph.SHARE,
                        tone = WordwayButtonTone.BURNT_ORANGE,
                        compact = true,
                        modifier = Modifier.weight(1f),
                        onClick = onShare,
                    )
                } else {
                    WordwaySecondaryButton(
                        text = "Đóng",
                        compact = true,
                        modifier = Modifier.weight(1f),
                        onClick = onDismiss,
                    )
                }
            }
        },
    ) {
        // 1. Visual Hero Photo Stage (or clean badge strip + add-photo chip when text-only)
        if (hasRealPhoto && coverPhotoUri != null) {
            val heroShape = RoundedCornerShape(22.dp)
            Box(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .height(192.dp)
                        .clip(heroShape)
                        .background(WordwayColors.SurfaceTonal)
                        .border(1.5.dp, WordwayColors.BorderCrisp, heroShape)
                        .semantics { contentDescription = "Phóng to ảnh của thẻ ${card.term}" }
                        .clickable { showPhotoZoom = true },
            ) {
                WordwayPhotoVisual(
                    photoUri = coverPhotoUri,
                    label = card.term,
                    modifier = Modifier.fillMaxSize(),
                    cornerRadius = 22.dp,
                    containerColor = WordwayColors.SurfaceTonal,
                )
                Box(
                    modifier =
                        Modifier
                            .align(Alignment.TopStart)
                            .padding(12.dp),
                ) {
                    WordwayPillTag(
                        text = masteryLabel,
                        background = masteryBg,
                        contentColor = masteryInk,
                        borderColor = null,
                    )
                }
                Box(
                    modifier =
                        Modifier
                            .align(Alignment.BottomEnd)
                            .padding(10.dp)
                            .size(44.dp)
                            .clip(CircleShape)
                            .background(WordwayColors.SurfaceElevated)
                            .border(1.5.dp, WordwayColors.ActionOrangePrimary, CircleShape)
                            .semantics { contentDescription = "Đổi ảnh" }
                            .clickable(onClick = onEditPhoto),
                    contentAlignment = Alignment.Center,
                ) {
                    WordwayIcon(
                        glyph = WordwayIconGlyph.EDIT,
                        tint = WordwayColors.ActionOrangePrimary,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        } else {
            val bannerShape = RoundedCornerShape(18.dp)
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .clip(bannerShape)
                        .background(
                            if (card.mastery == Mastery.MASTERED) {
                                WordwayColors.ActionGreenSoft
                            } else {
                                WordwayColors.HeroPeachBg
                            },
                        ).border(1.5.dp, WordwayColors.BorderTonal, bannerShape)
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                WordwayPillTag(
                    text = masteryLabel,
                    background = WordwayColors.SurfaceElevated,
                    contentColor = masteryInk,
                    borderColor = null,
                )
                WordwayTonalChip(
                    text = "Đổi ảnh",
                    icon = WordwayIconGlyph.PHOTO,
                    unselectedBg = WordwayColors.SurfaceElevated,
                    unselectedInk = WordwayColors.ActionOrangeInk,
                    onClick = onEditPhoto,
                )
            }
        }

        // 2. Term + Phonetic + Pos + Tactile Icon-Only Speaker Button (zero "Nghe" label)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                WordwayText(
                    text = card.term,
                    style = WordwayDesign.typography.headlineLarge.copy(fontSize = 26.sp),
                    fontWeight = FontWeight.ExtraBold,
                    color = WordwayColors.InkPrimary,
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    card.phonetic?.takeIf { it.isNotBlank() }?.let { phonetic ->
                        WordwayText(
                            text = phonetic,
                            style = WordwayDesign.typography.bodyMedium,
                            color = WordwayColors.InkSecondary,
                        )
                    }
                    WordwayPillTag(
                        text = WordwayDisplayLabels.partOfSpeechVi(card.partOfSpeech),
                        background = WordwayColors.SurfaceTonal,
                        contentColor = WordwayColors.InkSecondary,
                        borderColor = WordwayColors.BorderTonal,
                    )
                }
            }

            // Icon-only 3D tactile circular speaker CTA (48dp face + 3dp lip)
            Box(
                modifier =
                    Modifier
                        .size(width = 52.dp, height = 55.dp)
                        .semantics { contentDescription = "Nghe phát âm ${card.term}" }
                        .clickable(onClick = onSpeak),
            ) {
                Box(
                    modifier =
                        Modifier
                            .size(52.dp)
                            .align(Alignment.BottomCenter)
                            .clip(CircleShape)
                            .background(
                                if (isSpeaking) {
                                    WordwayColors.ActionOrangePrimary
                                } else {
                                    WordwayColors.BrandTangerineLip
                                },
                            ),
                )
                Box(
                    modifier =
                        Modifier
                            .size(52.dp)
                            .align(Alignment.TopCenter)
                            .clip(CircleShape)
                            .background(
                                if (isSpeaking) {
                                    WordwayColors.SurfaceWarmActive
                                } else {
                                    WordwayColors.HeroPeachBg
                                },
                            ).border(
                                width = 2.dp,
                                color =
                                    if (isSpeaking) {
                                        WordwayColors.ActionOrangePrimary
                                    } else {
                                        WordwayColors.BrandTangerineBorder
                                    },
                                shape = CircleShape,
                            ),
                    contentAlignment = Alignment.Center,
                ) {
                    WordwaySpeakerGlyph(
                        isActive = isSpeaking,
                        tint = WordwayColors.ActionOrangePrimary,
                        iconSize = 22.dp,
                    )
                }
            }
        }

        // 3. Elevated Meaning Card
        val meaningShape = RoundedCornerShape(18.dp)
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .clip(meaningShape)
                    .background(WordwayColors.SurfaceTonal)
                    .border(1.5.dp, WordwayColors.BorderTonal, meaningShape)
                    .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            WordwayText(
                text = "NGHĨA TIẾNG VIỆT",
                style = WordwayDesign.typography.labelNav.copy(letterSpacing = 0.6.sp),
                fontWeight = FontWeight.ExtraBold,
                color = WordwayColors.InkTertiary,
            )
            WordwayText(
                text = card.sense?.takeIf { it.isNotBlank() } ?: "Chưa có nghĩa",
                style = WordwayDesign.typography.headlineSmall,
                fontWeight = FontWeight.ExtraBold,
                color = WordwayColors.InkPrimary,
            )
        }

        // 4. Elevated Bilingual Example Card with icon-only Speaker replay & term highlight
        card.example?.let { example ->
            val exampleShape = RoundedCornerShape(18.dp)
            val highlightedExample =
                remember(example.target, card.term) {
                    buildAnnotatedString {
                        val hit = example.target.indexOf(card.term, ignoreCase = true)
                        if (hit < 0 || card.term.isBlank()) {
                            append(example.target)
                        } else {
                            append(example.target, 0, hit)
                            withStyle(
                                SpanStyle(
                                    color = WordwayColors.ActionOrangePrimary,
                                    fontWeight = FontWeight.ExtraBold,
                                ),
                            ) {
                                append(example.target, hit, hit + card.term.length)
                            }
                            append(example.target, hit + card.term.length, example.target.length)
                        }
                    }
                }

            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .clip(exampleShape)
                        .background(WordwayColors.SurfaceElevated)
                        .border(1.5.dp, WordwayColors.BorderCrisp, exampleShape)
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    WordwayText(
                        text = "VÍ DỤ",
                        style = WordwayDesign.typography.labelNav.copy(letterSpacing = 0.6.sp),
                        fontWeight = FontWeight.ExtraBold,
                        color = WordwayColors.InkTertiary,
                    )
                    if (onSpeakExample != null) {
                        Box(
                            modifier =
                                Modifier
                                    .size(36.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (isSpeakingExample) {
                                            WordwayColors.SurfaceWarmActive
                                        } else {
                                            WordwayColors.SurfaceTonal
                                        },
                                    ).border(
                                        width = 1.5.dp,
                                        color =
                                            if (isSpeakingExample) {
                                                WordwayColors.ActionOrangePrimary
                                            } else {
                                                WordwayColors.BorderTonal
                                            },
                                        shape = CircleShape,
                                    ).semantics { contentDescription = "Nghe câu ví dụ" }
                                    .clickable(onClick = onSpeakExample),
                            contentAlignment = Alignment.Center,
                        ) {
                            WordwaySpeakerGlyph(
                                isActive = isSpeakingExample,
                                tint = WordwayColors.ActionOrangePrimary,
                                iconSize = 16.dp,
                            )
                        }
                    }
                }
                BasicText(
                    text = highlightedExample,
                    style =
                        WordwayDesign.typography.bodyLarge.copy(
                            color = WordwayColors.InkPrimary,
                            fontWeight = FontWeight.SemiBold,
                        ),
                )
                if (example.native.isNotBlank()) {
                    WordwayText(
                        text = example.native,
                        style = WordwayDesign.typography.bodyMedium,
                        color = WordwayColors.InkSecondary,
                    )
                }
            }
        }

        // 5. Two Compact Memory Metrics Tiles
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            CardDetailMetricTile(
                icon = WordwayIconGlyph.REFRESH,
                label = "Đã ôn tập",
                value = "${card.schedule.totalRecalls} lượt",
                modifier = Modifier.weight(1f),
            )
            CardDetailMetricTile(
                icon = WordwayIconGlyph.CLOCK,
                label = "Chu kỳ nhắc",
                value = "${card.schedule.intervalDays} ngày",
                modifier = Modifier.weight(1f),
            )
        }
    }

    if (showPhotoZoom && coverPhotoUri != null) {
        CardPhotoZoomOverlay(
            photoUri = coverPhotoUri,
            term = card.term,
            sense = card.sense,
            onDismiss = { showPhotoZoom = false },
        )
    }
}

@Composable
private fun CardDetailMetricTile(
    icon: WordwayIconGlyph,
    label: String,
    value: String,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(14.dp)
    Row(
        modifier =
            modifier
                .clip(shape)
                .background(WordwayColors.SurfaceMuted)
                .border(1.dp, WordwayColors.BorderCrisp, shape)
                .padding(horizontal = 12.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier =
                Modifier
                    .size(30.dp)
                    .clip(CircleShape)
                    .background(WordwayColors.SurfaceElevated),
            contentAlignment = Alignment.Center,
        ) {
            WordwayIcon(
                glyph = icon,
                tint = WordwayColors.ActionOrangeInk,
                modifier = Modifier.size(15.dp),
                strokeWidth = 2.dp,
            )
        }
        Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
            WordwayText(
                text = label,
                style = WordwayDesign.typography.labelNav,
                color = WordwayColors.InkTertiary,
            )
            WordwayText(
                text = value,
                style = WordwayDesign.typography.labelChip.copy(fontFeatureSettings = "tnum"),
                fontWeight = FontWeight.ExtraBold,
                color = WordwayColors.InkPrimary,
            )
        }
    }
}

@Composable
private fun CardPhotoZoomOverlay(
    photoUri: String,
    term: String,
    sense: String?,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val fullBitmap by produceState<ImageBitmap?>(initialValue = null, key1 = photoUri) {
        value =
            withContext(Dispatchers.IO) {
                AndroidBitmapLoader
                    .decodeDownsampledUpright(
                        context = context,
                        sourceUriString = photoUri,
                        maxLongEdgePx = 1600,
                    )?.asImageBitmap()
            }
    }
    var zoomScale by remember { mutableFloatStateOf(1f) }
    var panOffset by remember { mutableStateOf(Offset.Zero) }
    val transformState =
        rememberTransformableState { scaleChange, panChange, _ ->
            val nextScale = (zoomScale * scaleChange).coerceIn(1f, 4f)
            zoomScale = nextScale
            panOffset =
                if (nextScale <= 1.02f) {
                    Offset.Zero
                } else {
                    Offset(
                        x = (panOffset.x + panChange.x).coerceIn(-480f, 480f),
                        y = (panOffset.y + panChange.y).coerceIn(-480f, 480f),
                    )
                }
        }

    Dialog(
        onDismissRequest = onDismiss,
        properties =
            DialogProperties(
                usePlatformDefaultWidth = false,
                decorFitsSystemWindows = false,
            ),
    ) {
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .background(Color(0xEE120E0B))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onDismiss,
                    ),
        ) {
            val bmp = fullBitmap
            if (bmp != null) {
                Image(
                    bitmap = bmp,
                    contentDescription = term,
                    contentScale = ContentScale.Fit,
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .padding(horizontal = 16.dp, vertical = 72.dp)
                            .graphicsLayer(
                                scaleX = zoomScale,
                                scaleY = zoomScale,
                                translationX = panOffset.x,
                                translationY = panOffset.y,
                            ).transformable(state = transformState),
                )
            } else {
                WordwayPhotoVisual(
                    photoUri = photoUri,
                    label = term,
                    cornerRadius = 24.dp,
                    modifier =
                        Modifier
                            .align(Alignment.Center)
                            .fillMaxWidth()
                            .padding(horizontal = 24.dp)
                            .height(320.dp),
                )
            }

            Box(
                modifier =
                    Modifier
                        .align(Alignment.TopEnd)
                        .statusBarsPadding()
                        .padding(16.dp)
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(WordwayColors.CameraGlass)
                        .border(1.5.dp, WordwayColors.CameraGlassStroke, CircleShape)
                        .semantics { contentDescription = "Đóng ảnh phóng to" }
                        .clickable(onClick = onDismiss),
                contentAlignment = Alignment.Center,
            ) {
                WordwayIcon(
                    glyph = WordwayIconGlyph.CLOSE,
                    tint = WordwayColors.InkOnDark,
                    modifier = Modifier.size(18.dp),
                )
            }

            Column(
                modifier =
                    Modifier
                        .align(Alignment.BottomCenter)
                        .navigationBarsPadding()
                        .padding(horizontal = 24.dp, vertical = 20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                WordwayText(
                    text = term,
                    style = WordwayDesign.typography.headlineSmall,
                    color = WordwayColors.InkOnDark,
                    textAlign = TextAlign.Center,
                )
                sense?.takeIf { it.isNotBlank() }?.let { senseText ->
                    WordwayText(
                        text = senseText,
                        style = WordwayDesign.typography.bodyMedium,
                        color = WordwayColors.InkOnDark.copy(alpha = 0.82f),
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
    }
}

@Composable
internal fun CardDetailHost(
    core: WordwayCore,
    ttsOrchestrator: TtsOrchestrator,
    photoCompressor: AndroidPhotoCompressor,
    stickerProcessor: AndroidMagicTouchStickerProcessor,
    cardId: String?,
    onDismiss: () -> Unit,
    onShareCardToFriends: ((String) -> Unit)? = null,
    onStatusNotice: (message: String, isError: Boolean) -> Unit = { _, _ -> },
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val view = LocalView.current
    val learnerState by core.learner.state.collectAsState()
    val cardsState by core.cards.state.collectAsState()
    val ttsState by ttsOrchestrator.state.collectAsState()
    val activeTargetLang = learnerState.activeTrack?.targetLanguage ?: TargetLanguage.EN
    val hapticsEnabled = learnerState.learner.hapticsEnabled

    var photoSourceSheetCard by remember { mutableStateOf<Card?>(null) }
    var pendingCropTarget by remember { mutableStateOf<Pair<String, String>?>(null) }
    var pendingGalleryCardId by remember { mutableStateOf<String?>(null) }
    var pendingCameraCapture by remember { mutableStateOf<Pair<String, File>?>(null) }
    var pendingCameraPermissionCard by remember { mutableStateOf<Card?>(null) }
    var pendingDeleteCard by remember { mutableStateOf<Card?>(null) }

    val pickVisualMediaLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
            val targetCardId = pendingGalleryCardId
            pendingGalleryCardId = null
            if (uri == null || targetCardId == null) return@rememberLauncherForActivityResult
            scope.launch {
                val compressedUri =
                    withContext(Dispatchers.IO) {
                        photoCompressor.compressAndStripExif(
                            sourceUri = uri,
                        )
                    }
                if (compressedUri != null) {
                    pendingCropTarget = targetCardId to compressedUri
                } else {
                    onStatusNotice("Không đọc được ảnh đã chọn. Hãy thử ảnh khác.", true)
                }
            }
        }

    val takePictureLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { captured ->
            val pending = pendingCameraCapture
            pendingCameraCapture = null
            if (pending == null) return@rememberLauncherForActivityResult
            val (targetCardId, tempFile) = pending
            if (!captured || !tempFile.exists() || tempFile.length() == 0L) {
                runCatching { tempFile.delete() }
                return@rememberLauncherForActivityResult
            }
            scope.launch {
                val compressedUri =
                    withContext(Dispatchers.IO) {
                        try {
                            photoCompressor.compressAndStripExif(
                                sourceUri = Uri.fromFile(tempFile),
                            )
                        } finally {
                            runCatching { tempFile.delete() }
                        }
                    }
                if (compressedUri != null) {
                    pendingCropTarget = targetCardId to compressedUri
                } else {
                    onStatusNotice("Không xử lý được ảnh vừa chụp. Hãy thử lại.", true)
                }
            }
        }

    fun launchCameraCaptureForCard(card: Card) {
        val captureResult =
            runCatching {
                val capturesDir = File(context.cacheDir, "card_camera_captures").apply { mkdirs() }
                val tempFile = File(capturesDir, "card-capture-${UUID.randomUUID()}.jpg")
                val contentUri =
                    FileProvider.getUriForFile(
                        context,
                        "${context.packageName}.fileprovider",
                        tempFile,
                    )
                pendingCameraCapture = card.id to tempFile
                takePictureLauncher.launch(contentUri)
            }
        if (captureResult.isFailure) {
            pendingCameraCapture?.second?.let { runCatching { it.delete() } }
            pendingCameraCapture = null
            onStatusNotice("Không mở được camera trên thiết bị này.", true)
        }
    }

    val cameraPermissionLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            val pendingCard = pendingCameraPermissionCard
            pendingCameraPermissionCard = null
            if (granted && pendingCard != null) {
                launchCameraCaptureForCard(pendingCard)
            } else if (!granted) {
                onStatusNotice("Cần cấp quyền Camera để chụp ảnh mới cho thẻ.", true)
            }
        }

    fun requestCameraCaptureForCard(card: Card) {
        val granted =
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        if (granted) {
            launchCameraCaptureForCard(card)
        } else {
            pendingCameraPermissionCard = card
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    val activeDetailCard =
        remember(cardId, cardsState.activeTrackId, cardsState.revision) {
            val id = cardId ?: return@remember null
            core.cards.card(id)
        }

    activeDetailCard?.let { card ->
        val exampleTargetText = card.example?.target.orEmpty()
        CardDetailSheet(
            card = card,
            targetLanguage = activeTargetLang,
            canShareToFriends = card.isEligibleForDirectMoment && onShareCardToFriends != null,
            isSpeaking =
                isTtsUtteranceActive(
                    ttsState = ttsState,
                    text = card.term,
                    language = activeTargetLang.languageCode,
                ),
            onSpeak = {
                launchSpeakTerm(
                    scope = scope,
                    ttsOrchestrator = ttsOrchestrator,
                    activeTrack = learnerState.activeTrack,
                    term = card.term,
                )
            },
            isSpeakingExample =
                exampleTargetText.isNotBlank() &&
                    isTtsUtteranceActive(
                        ttsState = ttsState,
                        text = exampleTargetText,
                        language = activeTargetLang.languageCode,
                    ),
            onSpeakExample =
                exampleTargetText.takeIf { it.isNotBlank() }?.let { exampleText ->
                    {
                        launchSpeakTerm(
                            scope = scope,
                            ttsOrchestrator = ttsOrchestrator,
                            activeTrack = learnerState.activeTrack,
                            term = exampleText,
                        )
                    }
                },
            onEditPhoto = { photoSourceSheetCard = card },
            onShare = {
                onDismiss()
                onShareCardToFriends?.invoke(card.id)
            },
            onRequestDelete = {
                onDismiss()
                pendingDeleteCard = card
            },
            onDismiss = onDismiss,
        )
    }

    photoSourceSheetCard?.let { card ->
        val editablePhotoUri =
            CardPhotoEditPolicy.resolveEditableSourcePhotoUri(
                coverPhotoUri = card.coverPhoto?.uri,
                allPhotoUris = card.photos.map { it.uri },
            )
        WordwayBottomSheet(
            title = "Đổi ảnh thẻ",
            subtitle = "Cắt lại, tách nhãn dán hoặc chọn ảnh mới cho “${card.term}”",
            headerTint = WordwayColors.HeroPeachBg,
            badgePose = WordwayMascotPose.CAMERA,
            onDismissRequest = { photoSourceSheetCard = null },
            footer = {
                WordwaySecondaryButton(
                    text = "Đóng",
                    compact = true,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = { photoSourceSheetCard = null },
                )
            },
        ) {
            if (editablePhotoUri != null) {
                WordwayPrimaryButton(
                    text = "Cắt lại / tách nhãn dán ảnh hiện tại",
                    icon = WordwayIconGlyph.SPARKLE,
                    tone = WordwayButtonTone.BURNT_ORANGE,
                    compact = true,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        photoSourceSheetCard = null
                        pendingCropTarget = card.id to editablePhotoUri
                    },
                )
            }
            WordwaySecondaryButton(
                text = "Chọn ảnh từ Thư viện",
                icon = WordwayIconGlyph.PHOTO,
                compact = true,
                modifier = Modifier.fillMaxWidth(),
                onClick = {
                    photoSourceSheetCard = null
                    pendingGalleryCardId = card.id
                    pickVisualMediaLauncher.launch(
                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                    )
                },
            )
            WordwaySecondaryButton(
                text = "Chụp ảnh mới",
                icon = WordwayIconGlyph.CAMERA,
                compact = true,
                modifier = Modifier.fillMaxWidth(),
                onClick = {
                    photoSourceSheetCard = null
                    requestCameraCaptureForCard(card)
                },
            )
        }
    }

    pendingCropTarget?.let { (targetCardId, sourcePhotoUri) ->
        WordwayPhotoCropSheet(
            sourcePhotoUri = sourcePhotoUri,
            photoCompressor = photoCompressor,
            stickerProcessor = stickerProcessor,
            onDismiss = { pendingCropTarget = null },
            onCropApplied = { croppedUri, _ ->
                when (
                    val outcome =
                        core.cards.addPhotoToCard(cardId = targetCardId, uri = croppedUri, setAsCover = true)
                ) {
                    is CardMutationOutcome.Succeeded -> {
                        core.playSoundEffect(SoundCue.CARD_SAVED)
                        WordwayAndroidHaptics.performSuccess(view, hapticsEnabled)
                        onStatusNotice("Đã cập nhật ảnh thẻ.", false)
                    }
                    is CardMutationOutcome.Failed -> {
                        onStatusNotice(outcome.messageVi, true)
                    }
                }
                pendingCropTarget = null
            },
            onStickerApplied = { stickerUri, _ ->
                when (
                    val outcome =
                        core.cards.addPhotoToCard(cardId = targetCardId, uri = stickerUri, setAsCover = true)
                ) {
                    is CardMutationOutcome.Succeeded -> {
                        core.playSoundEffect(SoundCue.CARD_SAVED)
                        WordwayAndroidHaptics.performSuccess(view, hapticsEnabled)
                        onStatusNotice("Đã tách và lưu nhãn dán vật thể cho thẻ.", false)
                    }
                    is CardMutationOutcome.Failed -> {
                        onStatusNotice(outcome.messageVi, true)
                    }
                }
                pendingCropTarget = null
            },
        )
    }

    pendingDeleteCard?.let { card ->
        WordwayDialog(
            title = "Xóa thẻ '${card.term}'?",
            onDismissRequest = { pendingDeleteCard = null },
            confirmText = "Xóa thẻ",
            confirmTone = WordwayButtonTone.DANGER,
            onConfirm = {
                when (val res = core.cards.deleteCard(card.id)) {
                    is CardDeleteOutcome.Deleted -> {
                        onStatusNotice("Đã xóa thẻ '${card.term}'.", false)
                    }
                    is CardDeleteOutcome.Failed -> {
                        onStatusNotice(res.messageVi, true)
                    }
                }
                pendingDeleteCard = null
            },
            dismissText = "Giữ lại",
            headerTint = WordwayColors.DangerSoft,
        ) {
            WordwayText(
                text = "Xóa vĩnh viễn thẻ và lịch ôn của từ này?",
                style = WordwayDesign.typography.bodyMedium,
                color = WordwayColors.InkSecondary,
            )
        }
    }
}

private fun cardMasteryBadge(card: Card): Triple<String, Color, Color> =
    when {
        card.isIncomplete ->
            Triple("Chưa đủ nghĩa", WordwayColors.DangerSoft, WordwayColors.DangerInk)
        card.mastery == Mastery.MASTERED ->
            Triple("Đã nhớ", WordwayColors.ActionGreenSoft, WordwayColors.PamGoodInk)
        card.mastery == Mastery.LEARNING ->
            Triple("Đang học", WordwayColors.SurfaceTonal, WordwayColors.ActionOrangeInk)
        else ->
            Triple("Mới", WordwayColors.SurfaceMuted, WordwayColors.InkSecondary)
    }
