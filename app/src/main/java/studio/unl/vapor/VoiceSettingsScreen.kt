// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import studio.unl.vapor.i18n.VaporI18n
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.VolumeUp
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import studio.unl.vapor.ui.components.VaporButton
import studio.unl.vapor.ui.components.VaporButtonStyle
import studio.unl.vapor.ui.components.VaporChip
import studio.unl.vapor.ui.components.VaporGhostIcons
import studio.unl.vapor.ui.components.VaporGroupTitle
import studio.unl.vapor.ui.components.VaporIcon
import studio.unl.vapor.ui.components.VaporIcons
import studio.unl.vapor.ui.components.VaporLazyPage
import studio.unl.vapor.ui.components.VaporSearchField
import studio.unl.vapor.ui.components.VaporSlider
import studio.unl.vapor.ui.components.VaporSwitchRow
import studio.unl.vapor.ui.components.VaporText
import studio.unl.vapor.ui.components.VaporTextField
import studio.unl.vapor.ui.components.VaporTextButton
import studio.unl.vapor.ui.components.vaporClickable
import studio.unl.vapor.ui.components.vaporPressOverlay
import studio.unl.vapor.ui.components.vaporSettingsContentPadding
import studio.unl.vapor.ui.components.rememberVaporInteractionSource
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporType
import studio.unl.vapor.ui.theme.VaporCorners
import studio.unl.vapor.resources.ResourceStatus
import studio.unl.vapor.voice.OnlineAsrClient
import studio.unl.vapor.voice.VoiceController
import studio.unl.vapor.voice.VoiceFeedbackBanner
import studio.unl.vapor.voice.VoiceFeedbackSeverity
import studio.unl.vapor.voice.tts.OnlineTtsEngine
import studio.unl.vapor.voice.VoiceModelSpec
import studio.unl.vapor.voice.VoiceModels
import studio.unl.vapor.voice.Zonos3ModelCatalog
import studio.unl.vapor.voice.Zonos3VoiceLabels
import studio.unl.vapor.voice.dirSize
import studio.unl.vapor.voice.formatBytes
import studio.unl.vapor.voice.tts.ImportedTtsModel
import studio.unl.vapor.voice.tts.TtsModelPackage
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 设置 → 语音：统一语音入口。
 * 语音输出分「在线语音 / 离线语音」两种合成方式，语音输入分「在线收音 / 离线收音」两种识别方式，
 * 其余朗读开关、语速、热词、试听都收在这一页里。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun VoiceSettingsScreen(
    voice: VoiceController,
    settings: VoiceSettings,
    onChange: (VoiceSettings) -> Unit,
    onOpenResources: () -> Unit,
    onBack: () -> Unit,
) {
    val statuses by voice.models.status.collectAsState()
    val importedModels by voice.userTts.models.collectAsState()
    val normalized = settings.normalized()
    val onlineTts = normalized.isOnlineTts
    val onlineAsr = normalized.isOnlineAsr
    val userSelected = !onlineTts && VoiceModels.isUserTtsId(normalized.ttsModelId)
    val builtinSelected = !onlineTts && !userSelected
    val selectedSpec = VoiceModels.ttsById(normalized.ttsModelId)
    val selectedImported = importedModels.firstOrNull { it.modelId == normalized.ttsModelId }
    val selectedStatus = statuses[selectedSpec.id] ?: voice.models.statusOf(selectedSpec)
    val selectedReady = when {
        onlineTts -> normalized.onlineTts.isConfigured()
        userSelected -> selectedImported?.packageInfo?.isLocallyPlayable() == true
        else -> selectedStatus == ResourceStatus.Ready
    }
    val selectedDownloading = builtinSelected &&
        (selectedStatus is ResourceStatus.Downloading || selectedStatus == ResourceStatus.Installing)
    val selectedTitle = when {
        onlineTts -> "在线语音"
        userSelected -> selectedImported?.title ?: "已删除的导入模型"
        else -> selectedSpec.title
    }
    val speakerCount = if (onlineTts) 1 else voice.ttsSpeakerCount(normalized.ttsModelId).coerceAtLeast(1)
    val speaker = normalized.ttsSpeakerId.coerceIn(0, speakerCount - 1)
    val usedBytes = VoiceModels.ALL.sumOf { spec ->
        if (statuses[spec.id] == ResourceStatus.Ready) dirSize(voice.models.dirOf(spec)) else 0L
    }

    val scope = rememberCoroutineScope()
    var importBusy by remember { mutableStateOf(false) }
    var importMessage by remember { mutableStateOf<String?>(null) }

    // 选中 ZONOS3-Mini 且模型就绪时后台预热 WebView / 权重，第一次试听不用再等初始化。
    LaunchedEffect(selectedSpec.id, selectedReady, onlineTts) {
        if (!onlineTts && selectedSpec.id == VoiceModels.ZONOS3_TTS_ID && selectedReady) voice.prewarmTts(normalized)
    }
    // 从后台 / 别的 App 回到这个页面时再补一次预热：ZONOS3 引擎若在后台被系统回收，立刻重新加载好。
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, selectedSpec.id, selectedReady, onlineTts) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME && !onlineTts &&
                selectedSpec.id == VoiceModels.ZONOS3_TTS_ID && selectedReady
            ) {
                voice.prewarmTts(normalized)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    fun runImport(label: String, block: suspend () -> Result<ImportedTtsModel>) {
        if (importBusy) return
        scope.launch {
            importBusy = true
            importMessage = VaporI18n.t("正在导入", "Importing ") + VaporI18n.localize(label) + "…"
            val result = block()
            importBusy = false
            importMessage = result.fold(
                onSuccess = { "已导入「${it.title}」，可在离线语音的合成引擎列表里选用" },
                onFailure = { error -> "导入失败：${error.message ?: VaporI18n.t("未知错误", "Unknown error")}" },
            )
        }
    }

    val zipPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) runImport("ZIP 模型包") { voice.userTts.importZip(uri) }
    }
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) runImport("模型文件夹") { voice.userTts.importFolder(uri) }
    }

    VaporLazyPage(
        title = "语音",
        onBack = onBack,
        largeTitle = false,
        contentPadding = vaporSettingsContentPadding(),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        voice.feedback?.let { feedback ->
            item(key = "feedback") {
                VoiceFeedbackBanner(
                    feedback = feedback,
                    onAction = { id -> VoiceModels.byId(id)?.let { voice.downloadModel(it) } },
                    onDismiss = { voice.dismissFeedback() },
                )
            }
        }

        // ── 语音输出：在线语音 / 离线语音 ────────────────────────────────────────
        item(key = "group-output") {
            VaporGroupTitle(title = "语音输出", ghost = VaporGhostIcons.Assistant)
        }
        item(key = "row-tts-mode") {
            VoiceModeCard(
                title = "语音合成",
                options = listOf(
                    VoiceSettings.TTS_MODE_ONLINE to "在线语音",
                    VoiceSettings.TTS_MODE_OFFLINE to "离线语音",
                ),
                selected = normalized.ttsMode,
                onSelect = { mode ->
                    if (mode != normalized.ttsMode) {
                        if (voice.speaking) voice.stopSpeaking()
                        onChange(normalized.copy(ttsMode = mode))
                    }
                },
            )
        }
        item(key = "row-autoread") {
            SettingsCard {
                SettingsSwitchRow(
                    title = "自动朗读回复",
                    checked = normalized.autoReadReplies,
                    leadingIcon = Icons.Outlined.VolumeUp,
                    onCheckedChange = { onChange(normalized.copy(autoReadReplies = it)) },
                )
                SettingsSwitchRow(
                    title = "跟随朗读",
                    checked = normalized.followReading,
                    onCheckedChange = { onChange(normalized.copy(followReading = it)) },
                )
            }
        }
        item(key = "row-speed") {
            SettingsCard(contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    VaporText(
                        text = "语速与听感",
                        modifier = Modifier.weight(1f),
                        style = VaporType.BodySmall,
                        color = VaporColors.OnSurface,
                    )
                    VaporText(
                        text = "${"%.2f".format(normalized.ttsSpeed)}x",
                        style = VaporType.Caption,
                        color = VaporColors.OnSurfaceVariant,
                    )
                }
                Spacer(Modifier.height(8.dp))
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    SPEED_PRESETS.forEach { preset ->
                        VaporChip(
                            text = preset.label,
                            selected = abs(normalized.ttsSpeed - preset.speed) < 0.005f,
                            onClick = { onChange(normalized.copy(ttsSpeed = preset.speed)) },
                            small = true,
                        )
                    }
                }
                Spacer(Modifier.height(6.dp))
                VaporSlider(
                    value = normalized.ttsSpeed,
                    onValueChange = { onChange(normalized.copy(ttsSpeed = it)) },
                    valueRange = VoiceSettings.MIN_SPEED..VoiceSettings.MAX_SPEED,
                )
            }
        }

        if (onlineTts) {
            // ── 在线语音：OpenAI 兼容 /audio/speech ──────────────────────────────
            item(key = "group-online-tts") {
                VaporGroupTitle(title = "在线语音", ghost = VaporGhostIcons.Sparkle)
            }
            item(key = "row-online-tts-config") {
                OnlineTtsConfigCard(
                    config = normalized.onlineTts,
                    speaking = voice.speaking,
                    onChange = { next -> onChange(normalized.copy(onlineTts = next)) },
                    onPreview = {
                        val next = normalized.copy(ttsMode = VoiceSettings.TTS_MODE_ONLINE)
                        voice.speak("你好，我是 Vapor，这是在线语音试听。", next)
                    },
                    onStop = { voice.stopSpeaking() },
                )
            }
        } else {
            // ── 离线语音：本机模型 / 导入模型 ───────────────────────────────────────
            item(key = "group-tts") {
                VaporGroupTitle(title = "离线语音", ghost = VaporGhostIcons.Sparkle)
            }
            item(key = "engine-list") {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    VoiceModels.TTS_MODELS.forEach { spec ->
                        TtsEngineOptionRow(
                            spec = spec,
                            selected = spec.id == normalized.ttsModelId,
                            status = statuses[spec.id] ?: voice.models.statusOf(spec),
                            onSelect = {
                                if (spec.id != normalized.ttsModelId) {
                                    if (voice.speaking) voice.stopSpeaking()
                                    val nextSpeaker = if (
                                        spec.id == VoiceModels.ZONOS3_TTS_ID &&
                                        normalized.ttsModelId != VoiceModels.ZONOS3_TTS_ID
                                    ) VoiceModels.ZONOS3_DEFAULT_SPEAKER else normalized.ttsSpeakerId
                                    onChange(normalized.copy(ttsModelId = spec.id, ttsSpeakerId = nextSpeaker))
                                }
                            },
                            onDownload = { voice.downloadModel(spec) },
                            onCancel = { voice.deleteModel(spec) },
                        )
                    }
                    importedModels.forEach { record ->
                        ImportedEngineRow(
                            record = record,
                            selected = record.modelId == normalized.ttsModelId,
                            importBusy = importBusy,
                            onSelect = {
                                if (record.modelId != normalized.ttsModelId) {
                                    if (voice.speaking) voice.stopSpeaking()
                                    onChange(normalized.copy(ttsModelId = record.modelId, ttsSpeakerId = 0))
                                }
                            },
                            onDelete = {
                                scope.launch {
                                    val result = voice.deleteUserTtsModel(record.modelId)
                                    importMessage = result.fold(
                                        onSuccess = { "已删除「${record.title}」" },
                                        onFailure = { "删除失败：${it.message ?: VaporI18n.t("未知错误", "Unknown error")}" },
                                    )
                                    if (normalized.ttsModelId == record.modelId) {
                                        onChange(normalized.copy(ttsModelId = VoiceModels.KOKORO_TTS_ID))
                                    }
                                }
                            },
                        )
                    }
                }
            }
            item(key = "row-speaker") {
                when {
                    selectedImported != null && speakerCount > 1 -> VitsSpeakerCard(
                        speaker = speaker,
                        speakerCount = speakerCount,
                        title = "导入模型音色编号",
                        onSpeakerChange = { onChange(normalized.copy(ttsSpeakerId = it.roundToInt().coerceIn(0, speakerCount - 1))) },
                    )
                    selectedImported != null -> Unit
                    selectedSpec.id == VoiceModels.ZONOS3_TTS_ID -> Zonos3VoiceCard(
                        speaker = speaker,
                        ready = selectedReady,
                        speaking = voice.speaking,
                        onPick = { sid ->
                            val next = normalized.copy(ttsSpeakerId = sid)
                            onChange(next)
                            if (selectedReady) {
                                voice.speak(Zonos3VoiceLabels.previewText(sid), next)
                            }
                        },
                        onStop = { voice.stopSpeaking() },
                    )
                    selectedSpec.id == VoiceModels.KOKORO_TTS_ID -> KokoroVoiceCard(
                        speaker = speaker,
                        ready = selectedReady,
                        onPick = { sid ->
                            val next = normalized.copy(ttsSpeakerId = sid)
                            onChange(next)
                            if (selectedReady) {
                                voice.speak(previewSample(normalized.ttsModelId, selectedImported?.packageInfo), next)
                            }
                        },
                    )
                    else -> VitsSpeakerCard(
                        speaker = speaker,
                        speakerCount = speakerCount,
                        onSpeakerChange = { onChange(normalized.copy(ttsSpeakerId = it.roundToInt().coerceIn(0, speakerCount - 1))) },
                    )
                }
            }
            if (selectedSpec.id == VoiceModels.ZONOS3_TTS_ID) {
                item(key = "row-zonos3-tuning") {
                    Zonos3TuningCard(
                        tuning = normalized.zonos3,
                        onChange = { onChange(normalized.copy(zonos3 = it)) },
                    )
                }
            }
            item(key = "row-preview") {
                SettingsCard(contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        VaporText(
                            text = "试听",
                            style = VaporType.BodySmall,
                            color = VaporColors.OnSurface,
                        )
                        Spacer(Modifier.size(8.dp))
                        VaporText(
                            text = selectedTitle,
                            modifier = Modifier.weight(1f),
                            style = VaporType.Caption,
                            color = VaporColors.OnSurfaceVariant,
                            maxLines = 1,
                            textAlign = TextAlign.End,
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    val previewButtonText = when {
                        voice.speaking -> "停止试听"
                        userSelected -> when {
                            selectedReady -> "试听"
                            selectedImported == null -> "请重新导入模型"
                            !selectedImported.packageInfo.isLocallyPlayable() -> "仅支持服务端推理"
                            else -> "模型不可用"
                        }
                        selectedReady -> "试听"
                        selectedStatus is ResourceStatus.Downloading ->
                            "正在下载 ${(selectedStatus.progress * 100).toInt().coerceIn(0, 100)}%…"
                        selectedStatus == ResourceStatus.Installing -> "正在校验安装…"
                        else -> "下载${engineShortName(selectedSpec)}模型（${selectedSpec.sizeLabel}）"
                    }
                    val previewEnabled = voice.speaking || selectedReady || (builtinSelected && !selectedDownloading)
                    VaporButton(
                        text = previewButtonText,
                        enabled = previewEnabled,
                        style = if (voice.speaking || selectedReady) VaporButtonStyle.Primary else VaporButtonStyle.Ghost,
                        onClick = {
                            when {
                                voice.speaking -> voice.stopSpeaking()
                                selectedReady -> voice.speak(
                                    previewSample(normalized.ttsModelId, selectedImported?.packageInfo),
                                    normalized,
                                )
                                builtinSelected -> {
                                    // 未下载时先下载，完成后按钮会自动变成「试听」。
                                    voice.downloadModel(selectedSpec)
                                }
                            }
                        },
                    )
                    val preparingHint = voice.ttsPreparing?.takeIf {
                        builtinSelected && normalized.ttsModelId == VoiceModels.ZONOS3_TTS_ID
                    }
                    // ZONOS3 合成失败 / 中途卡住时顶部的 feedback 横幅经常滚出屏幕，这里在试听按钮下方再提示一次。
                    val runtimeErrorHint = voice.feedback?.takeIf {
                        builtinSelected && normalized.ttsModelId == VoiceModels.ZONOS3_TTS_ID &&
                            !voice.speaking && it.severity == VoiceFeedbackSeverity.Error
                    }?.message
                    val previewHint = when {
                        preparingHint != null -> {
                            val localizedHint = VaporI18n.localize(preparingHint)
                            if (voice.speaking) {
                                VaporI18n.t(
                                    "$preparingHint（首次加载较慢，完成后自动开始试听）",
                                    "$localizedHint (slow to load the first time; preview starts automatically when done)",
                                )
                            } else {
                                preparingHint
                            }
                        }
                        runtimeErrorHint != null -> runtimeErrorHint
                        userSelected && selectedImported == null -> "导入模型已不存在，请重新导入"
                        userSelected && !selectedReady -> "该模型仅支持服务端推理，手机端无法加载"
                        builtinSelected && selectedStatus is ResourceStatus.Failed ->
                            "下载失败：${(selectedStatus as ResourceStatus.Failed).message}"
                        selectedDownloading -> VaporI18n.t(
                            "正在下载「${selectedSpec.title}」…",
                            "Downloading “${VaporI18n.localize(selectedSpec.title)}”…",
                        )
                        else -> null
                    }
                    if (previewHint != null) {
                        VaporText(
                            text = previewHint,
                            modifier = Modifier.padding(top = 8.dp),
                            style = VaporType.Caption.copy(fontSize = 12.sp, lineHeight = 17.sp),
                            color = VaporColors.TextTertiary,
                        )
                    }
                }
            }

            item(key = "group-import") {
                VaporGroupTitle(title = "离线语音 · 导入模型", ghost = VaporGhostIcons.Hub)
            }
            item(key = "row-import") {
                ImportModelsCard(
                    busy = importBusy,
                    message = importMessage,
                    onPickZip = { zipPicker.launch(arrayOf("application/zip", "application/x-zip-compressed", "*/*")) },
                    onPickFolder = { folderPicker.launch(null) },
                )
            }
        }

        // ── 语音输入：在线收音 / 离线收音 ────────────────────────────────────────
        item(key = "group-input") {
            VaporGroupTitle(title = "语音输入", ghost = VaporGhostIcons.Mic)
        }
        item(key = "row-asr-mode") {
            VoiceModeCard(
                title = "语音识别",
                options = listOf(
                    VoiceSettings.ASR_MODE_ONLINE to "在线收音",
                    VoiceSettings.ASR_MODE_OFFLINE to "离线收音",
                ),
                selected = normalized.asrMode,
                onSelect = { mode ->
                    if (mode != normalized.asrMode) {
                        if (voice.recording || voice.transcribing || voice.correcting) voice.cancelListening()
                        onChange(normalized.copy(asrMode = mode))
                    }
                },
            )
        }
        if (onlineAsr) {
            item(key = "row-online-asr-config") {
                OnlineAsrConfigCard(
                    config = normalized.onlineAsr,
                    onChange = { next -> onChange(normalized.copy(onlineAsr = next)) },
                )
            }
        } else {
            item(key = "asr-models") {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    VoiceModels.ASR_MODELS.forEach { spec ->
                        AsrModelOptionRow(
                            spec = spec,
                            status = statuses[spec.id] ?: voice.models.statusOf(spec),
                            selected = spec.id == normalized.asrModelId,
                            onSelect = {
                                if (spec.id != normalized.asrModelId) {
                                    if (voice.recording || voice.transcribing || voice.correcting) voice.cancelListening()
                                    val next = normalized.copy(asrModelId = spec.id)
                                    onChange(next)
                                    voice.prewarmAsr(next)
                                }
                            },
                            onDownload = { voice.downloadModel(spec) },
                            onCancel = { voice.deleteModel(spec) },
                        )
                    }
                    StreamModelOptionRow(
                        spec = VoiceModels.STREAM,
                        status = statuses[VoiceModels.STREAM_ID] ?: voice.models.statusOf(VoiceModels.STREAM),
                        onDownload = { voice.downloadModel(VoiceModels.STREAM) },
                        onCancel = { voice.deleteModel(VoiceModels.STREAM) },
                    )
                    SettingsCard {
                        SettingsLinkRow(
                            title = "资源管理",
                            value = if (usedBytes > 0) formatBytes(usedBytes) else null,
                            leadingIcon = Icons.Outlined.FolderOpen,
                            onClick = onOpenResources,
                        )
                    }
                }
            }
        }
        item(key = "row-hotwords") {
            HotwordsCard(
                hotwords = normalized.hotwords,
                onSave = { next -> onChange(normalized.copy(hotwords = next)) },
            )
        }
    }
}

/**
 * 「在线 / 离线」二选一切换卡：标题 + 说明 + 一排 VaporChip。
 * 在线语音 / 离线语音、在线收音 / 离线收音都用它，保持同一套交互与视觉。
 */
@Composable
private fun VoiceModeCard(
    title: String,
    options: List<Pair<String, String>>,
    selected: String,
    onSelect: (String) -> Unit,
) {
    SettingsCard(contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp)) {
        VaporText(
            text = title,
            style = VaporType.BodySmall,
            color = VaporColors.OnSurface,
        )
        Spacer(Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            options.forEach { (value, label) ->
                VaporChip(
                    text = label,
                    selected = selected == value,
                    onClick = { if (selected != value) onSelect(value) },
                    small = true,
                )
            }
        }
    }
}

/** 在线语音配置卡：OpenAI 兼容 /audio/speech 的地址、Key、模型名、音色名 + 试听 / 测试连接。 */
@Composable
private fun OnlineTtsConfigCard(
    config: OnlineTtsConfig,
    speaking: Boolean,
    onChange: (OnlineTtsConfig) -> Unit,
    onPreview: () -> Unit,
    onStop: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var probing by remember { mutableStateOf(false) }
    var probeText by remember { mutableStateOf<String?>(null) }
    val normalized = config.normalized()
    val configured = normalized.isConfigured()
    SettingsCard(
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            VaporText("服务地址（写到 /v1）", style = VaporType.Caption, color = VaporColors.OnSurfaceVariant)
            VaporTextField(
                value = config.baseUrl,
                onValueChange = { onChange(config.copy(baseUrl = it)) },
                modifier = Modifier.fillMaxWidth(),
                placeholder = "https://api.openai.com/v1",
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            )
        }
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            VaporText("API Key · 可留空", style = VaporType.Caption, color = VaporColors.OnSurfaceVariant)
            VaporTextField(
                value = config.apiKey,
                onValueChange = { onChange(config.copy(apiKey = it)) },
                modifier = Modifier.fillMaxWidth(),
                placeholder = "sk-…",
                singleLine = true,
            )
        }
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            VaporText("模型名", style = VaporType.Caption, color = VaporColors.OnSurfaceVariant)
            VaporTextField(
                value = config.model,
                onValueChange = { onChange(config.copy(model = it)) },
                modifier = Modifier.fillMaxWidth(),
                placeholder = "tts-1 / gpt-4o-mini-tts",
                singleLine = true,
            )
        }
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            VaporText("音色名 · 可留空", style = VaporType.Caption, color = VaporColors.OnSurfaceVariant)
            VaporTextField(
                value = config.voice,
                onValueChange = { onChange(config.copy(voice = it)) },
                modifier = Modifier.fillMaxWidth(),
                placeholder = "留空用服务端默认（alloy）",
                singleLine = true,
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            VaporButton(
                text = when {
                    speaking -> "停止试听"
                    configured -> "试听"
                    else -> "先填地址与模型名"
                },
                enabled = speaking || configured,
                style = if (speaking || configured) VaporButtonStyle.Primary else VaporButtonStyle.Ghost,
                modifier = Modifier.weight(1f),
                onClick = { if (speaking) onStop() else onPreview() },
            )
            VaporButton(
                text = if (probing) "正在连接…" else "测试连接",
                enabled = !probing && configured,
                style = VaporButtonStyle.Ghost,
                modifier = Modifier.weight(1f),
                onClick = {
                    if (!probing) {
                        scope.launch {
                            probing = true
                            probeText = null
                            val result = withContext(Dispatchers.IO) { OnlineTtsEngine.probe(normalized) }
                            probing = false
                            probeText = result.fold(
                                onSuccess = { it },
                                onFailure = { "连接失败：${it.message ?: VaporI18n.t("未知错误", "Unknown error")}" },
                            )
                        }
                    }
                },
            )
        }
        if (probeText != null) {
            VaporText(
                text = probeText.orEmpty(),
                style = VaporType.Caption.copy(fontSize = 12.sp, lineHeight = 17.sp),
                color = if (probeText.orEmpty().startsWith("连接成功")) VaporColors.Success else VaporColors.Error,
            )
        }
    }
}

/** 在线收音配置卡：OpenAI 兼容 /audio/transcriptions 的地址、Key、模型名、语言 + 测试连接。 */
@Composable
private fun OnlineAsrConfigCard(
    config: OnlineAsrConfig,
    onChange: (OnlineAsrConfig) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var probing by remember { mutableStateOf(false) }
    var probeText by remember { mutableStateOf<String?>(null) }
    val normalized = config.normalized()
    val configured = normalized.isConfigured()
    SettingsCard(
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            VaporText("服务地址（写到 /v1）", style = VaporType.Caption, color = VaporColors.OnSurfaceVariant)
            VaporTextField(
                value = config.baseUrl,
                onValueChange = { onChange(config.copy(baseUrl = it)) },
                modifier = Modifier.fillMaxWidth(),
                placeholder = "https://api.openai.com/v1",
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            )
        }
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            VaporText("API Key · 可留空", style = VaporType.Caption, color = VaporColors.OnSurfaceVariant)
            VaporTextField(
                value = config.apiKey,
                onValueChange = { onChange(config.copy(apiKey = it)) },
                modifier = Modifier.fillMaxWidth(),
                placeholder = "sk-…",
                singleLine = true,
            )
        }
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            VaporText("模型名", style = VaporType.Caption, color = VaporColors.OnSurfaceVariant)
            VaporTextField(
                value = config.model,
                onValueChange = { onChange(config.copy(model = it)) },
                modifier = Modifier.fillMaxWidth(),
                placeholder = "whisper-1 / FunAudioLLM/SenseVoiceSmall",
                singleLine = true,
            )
        }
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            VaporText("语言 · 可留空", style = VaporType.Caption, color = VaporColors.OnSurfaceVariant)
            VaporTextField(
                value = config.language,
                onValueChange = { onChange(config.copy(language = it)) },
                modifier = Modifier.fillMaxWidth(),
                placeholder = "zh / en / 留空自动识别",
                singleLine = true,
            )
        }
        VaporButton(
            text = if (probing) "正在连接…" else "测试连接",
            enabled = !probing && configured,
            style = VaporButtonStyle.Ghost,
            onClick = {
                if (!probing) {
                    scope.launch {
                        probing = true
                        probeText = null
                        val result = withContext(Dispatchers.IO) { OnlineAsrClient.probe(normalized) }
                        probing = false
                        probeText = result.fold(
                            onSuccess = { it },
                            onFailure = { "连接失败：${it.message ?: VaporI18n.t("未知错误", "Unknown error")}" },
                        )
                    }
                }
            },
        )
        if (probeText != null) {
            VaporText(
                text = probeText.orEmpty(),
                style = VaporType.Caption.copy(fontSize = 12.sp, lineHeight = 17.sp),
                color = if (probeText.orEmpty().startsWith("连接成功")) VaporColors.Success else VaporColors.Error,
            )
        }
    }
}

// ---------------------------------------------------------------- 导入模型 UI

/** 语音输入自定义热词：展开后用多行文本框编辑，点「保存」才写回设置，避免每敲一个字就落盘。 */
@Composable
private fun HotwordsCard(
    hotwords: List<String>,
    onSave: (List<String>) -> Unit,
) {
    var editing by remember { mutableStateOf(false) }
    var draft by remember(hotwords) { mutableStateOf(VoiceSettings.formatHotwords(hotwords)) }
    SettingsCard(contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                VaporText(
                    text = "自定义热词",
                    style = VaporType.BodySmall,
                    color = VaporColors.OnSurface,
                )
            }
            VaporTextButton(
                text = if (editing) "收起" else "编辑",
                onClick = {
                    if (!editing) draft = VoiceSettings.formatHotwords(hotwords)
                    editing = !editing
                },
            )
        }
        if (editing) {
            Spacer(Modifier.height(8.dp))
            VaporTextField(
                value = draft,
                onValueChange = { draft = it },
                modifier = Modifier.fillMaxWidth(),
                placeholder = "每行一个，例如：Vapor\nTransformer",
                singleLine = false,
                minLines = 4,
                maxLines = 8,
            )
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                VaporTextButton(
                    text = "取消",
                    onClick = {
                        draft = VoiceSettings.formatHotwords(hotwords)
                        editing = false
                    },
                )
                VaporButton(
                    text = "保存",
                    style = VaporButtonStyle.Primary,
                    onClick = {
                        onSave(VoiceSettings.parseHotwords(draft))
                        editing = false
                    },
                )
            }
        }
    }
}

@Composable
private fun ImportedEngineRow(
    record: ImportedTtsModel,
    selected: Boolean,
    importBusy: Boolean,
    onSelect: () -> Unit,
    onDelete: () -> Unit,
) {
    val interaction = rememberVaporInteractionSource()
    val info = record.packageInfo
    val playable = info.isLocallyPlayable()
    val langs = info.languages.map { it.lowercase() }.distinct()
    val langLabel = when {
        langs.isEmpty() -> VaporI18n.t("语言未标注", "Unknown language")
        else -> langs.joinToString("/") { l ->
            when (l) {
                "zh" -> VaporI18n.t("中", "ZH")
                "en" -> VaporI18n.t("英", "EN")
                "ja", "jp" -> VaporI18n.t("日", "JA")
                else -> l
            }
        }
    }
    val tag = buildString {
        append(langLabel)
        if (info.mixedLanguage) append(VaporI18n.t(" · 中英混读", " · mixed ZH/EN"))
        append(" · ")
        append(
            if (playable) VaporI18n.t("GPL 系本地 ONNX", "GPL local ONNX")
            else VaporI18n.t("仅服务端权重", "server-only"),
        )
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(VaporCorners.Soft)
            .background(if (selected) VaporColors.SurfaceContainerHigh else VaporColors.Surface1)
            .border(
                1.dp,
                if (selected) VaporColors.Primary.copy(alpha = 0.55f) else VaporColors.ComposerBorder,
                VaporCorners.Soft,
            )
            .vaporPressOverlay(interaction)
            .vaporClickable(interaction, onClick = { if (playable) onSelect() })
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioMark(selected = selected)
        Spacer(Modifier.size(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            VaporText(
                text = record.title,
                style = VaporType.ItemHeadline,
                color = VaporColors.OnSurface,
                maxLines = 1,
            )
            Spacer(Modifier.height(4.dp))
            EngineTag(tag)
            Spacer(Modifier.height(4.dp))
            VaporText(
                text = buildString {
                    append(VaporI18n.t("用户导入", "User imported")).append(" · ").append(formatBytes(record.sizeBytes))
                    if (playable) {
                        append(" · ").append(VaporI18n.t("音色", "Voices")).append(" ")
                            .append(record.packageInfo.speakerCount.coerceAtLeast(1))
                    }
                    if (info.license.isNotBlank()) append(" · ${info.license.take(32)}")
                },
                style = VaporType.Caption,
                color = if (playable) VaporColors.OnSurfaceVariant else VaporColors.TextTertiary,
                maxLines = 2,
            )
        }
        Spacer(Modifier.size(4.dp))
        Column(horizontalAlignment = Alignment.End) {
            when {
                !playable -> Unit
                selected -> VaporIcon(
                    imageVector = VaporIcons.Check,
                    contentDescription = VaporI18n.localize("已选用"),
                    tint = VaporColors.Success,
                    modifier = Modifier.size(20.dp),
                )
                else -> VaporTextButton(text = "选用", onClick = onSelect)
            }
            VaporTextButton(text = "删除", enabled = !importBusy, onClick = onDelete)
        }
    }
}

@Composable
private fun ImportModelsCard(
    busy: Boolean,
    message: String?,
    onPickZip: () -> Unit,
    onPickFolder: () -> Unit,
) {
    SettingsCard(contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp)) {
        VaporText(
            text = "导入模型包",
            style = VaporType.BodySmall,
            color = VaporColors.OnSurface,
        )
        Spacer(Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            VaporButton(
                text = if (busy) "导入中…" else "导入 ZIP",
                enabled = !busy,
                style = VaporButtonStyle.Ghost,
                modifier = Modifier.weight(1f),
                onClick = onPickZip,
            )
            VaporButton(
                text = if (busy) "请稍候…" else "导入文件夹",
                enabled = !busy,
                style = VaporButtonStyle.Ghost,
                modifier = Modifier.weight(1f),
                onClick = onPickFolder,
            )
        }
        if (message != null) {
            Spacer(Modifier.height(6.dp))
            VaporText(
                text = message,
                style = VaporType.Caption.copy(fontSize = 12.sp, lineHeight = 17.sp),
                color = VaporColors.Primary,
            )
        }
    }
}

/** 语速快捷预设：软萌偏快、舒缓偏慢；点一下立即生效，滑块仍可继续微调。 */
private data class SpeedPreset(val label: String, val speed: Float)

private val SPEED_PRESETS = listOf(
    SpeedPreset("0.9x 舒缓", 0.9f),
    SpeedPreset("1.0x 标准", 1.0f),
    SpeedPreset("1.1x 轻快", 1.1f),
    SpeedPreset("1.25x 软萌", 1.25f),
)

/** 整句识别模型行：SenseVoice / FireRedASR2 二选一，点整行切换；右侧按钮下载 / 取消 / 重试 / 选用。 */
@Composable
private fun AsrModelOptionRow(
    spec: VoiceModelSpec,
    status: ResourceStatus,
    selected: Boolean,
    onSelect: () -> Unit,
    onDownload: () -> Unit,
    onCancel: () -> Unit,
) {
    val title = when (spec.id) {
        VoiceModels.SENSE_ID -> "SenseVoice 整句"
        VoiceModels.ASR_ID -> "FireRedASR2 整句"
        else -> spec.title
    }
    val ready = status == ResourceStatus.Ready
    val active = selected && ready
    val interaction = rememberVaporInteractionSource()
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(VaporCorners.Soft)
            .background(if (active) VaporColors.SurfaceContainerHigh else VaporColors.Surface1)
            .border(
                1.dp,
                if (active) VaporColors.Primary.copy(alpha = 0.55f) else VaporColors.ComposerBorder,
                VaporCorners.Soft,
            )
            .vaporPressOverlay(interaction)
            .vaporClickable(interaction) {
                when (status) {
                    ResourceStatus.Ready -> onSelect()
                    ResourceStatus.NotDownloaded, is ResourceStatus.Failed -> onDownload()
                    else -> Unit
                }
            }
            .padding(horizontal = 14.dp, vertical = 11.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            RadioMark(selected = active)
            Spacer(Modifier.size(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                VaporText(
                    text = title,
                    style = VaporType.BodySmall,
                    color = VaporColors.OnSurface,
                    maxLines = 1,
                )
                Spacer(Modifier.height(3.dp))
                VaporText(
                    text = engineStatusText(spec, status),
                    style = VaporType.Caption,
                    color = engineStatusColor(status),
                    maxLines = 1,
                )
            }
            Spacer(Modifier.size(6.dp))
            when (status) {
                ResourceStatus.NotDownloaded -> VaporTextButton(text = "下载", onClick = onDownload)
                is ResourceStatus.Downloading -> VaporTextButton(text = "取消", onClick = onCancel)
                ResourceStatus.Installing -> VaporText(
                    text = "安装中",
                    modifier = Modifier.padding(horizontal = 8.dp),
                    style = VaporType.Caption,
                    color = VaporColors.OnSurfaceVariant,
                )
                ResourceStatus.Ready -> if (active) {
                    VaporIcon(
                        imageVector = VaporIcons.Check,
                        contentDescription = VaporI18n.localize("已选用"),
                        tint = VaporColors.Success,
                        modifier = Modifier.size(20.dp),
                    )
                } else {
                    VaporTextButton(text = "选用", onClick = onSelect)
                }
                is ResourceStatus.Failed -> VaporTextButton(text = "重试", onClick = onDownload)
            }
        }
        if (status is ResourceStatus.Downloading) {
            Spacer(Modifier.height(8.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(3.dp)
                    .background(VaporColors.SurfaceContainerHighest),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(status.progress.coerceIn(0f, 1f))
                        .height(3.dp)
                        .background(VaporColors.Primary),
                )
            }
        }
    }
}

/** 流式预览模型行：只负责边说边出字，不是整句识别模型的备选。 */
@Composable
private fun StreamModelOptionRow(
    spec: VoiceModelSpec,
    status: ResourceStatus,
    onDownload: () -> Unit,
    onCancel: () -> Unit,
) {
    SettingsCard(contentPadding = PaddingValues(horizontal = 14.dp, vertical = 11.dp)) {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    VaporText(
                        text = "Paraformer 流式预览",
                        style = VaporType.BodySmall,
                        color = VaporColors.OnSurface,
                        maxLines = 1,
                    )
                    Spacer(Modifier.height(3.dp))
                    VaporText(
                        text = engineStatusText(spec, status),
                        style = VaporType.Caption,
                        color = engineStatusColor(status),
                        maxLines = 1,
                    )
                }
                Spacer(Modifier.size(6.dp))
                when (status) {
                    ResourceStatus.NotDownloaded -> VaporTextButton(text = "下载", onClick = onDownload)
                    is ResourceStatus.Downloading -> VaporTextButton(text = "取消", onClick = onCancel)
                    ResourceStatus.Installing -> VaporText(
                        text = "安装中",
                        modifier = Modifier.padding(horizontal = 8.dp),
                        style = VaporType.Caption,
                        color = VaporColors.OnSurfaceVariant,
                    )
                    ResourceStatus.Ready -> VaporTextButton(text = "删除", onClick = onCancel, isDanger = true)
                    is ResourceStatus.Failed -> VaporTextButton(text = "重试", onClick = onDownload)
                }
            }
            if (status is ResourceStatus.Downloading) {
                Spacer(Modifier.height(8.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.dp)
                        .background(VaporColors.SurfaceContainerHighest),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(status.progress.coerceIn(0f, 1f))
                            .height(3.dp)
                            .background(VaporColors.Primary),
                    )
                }
            }
        }
    }
}

/** 合成引擎选择卡片：点整行切换引擎；右侧按钮直接下载 / 取消 / 重试 / 选用。 */
@Composable
private fun TtsEngineOptionRow(
    spec: VoiceModelSpec,
    selected: Boolean,
    status: ResourceStatus,
    onSelect: () -> Unit,
    onDownload: () -> Unit,
    onCancel: () -> Unit,
) {
    val interaction = rememberVaporInteractionSource()
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(VaporCorners.Soft)
            .background(if (selected) VaporColors.SurfaceContainerHigh else VaporColors.Surface1)
            .border(
                1.dp,
                if (selected) VaporColors.Primary.copy(alpha = 0.55f) else VaporColors.ComposerBorder,
                VaporCorners.Soft,
            )
            .vaporPressOverlay(interaction)
            .vaporClickable(interaction, onClick = onSelect)
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            RadioMark(selected = selected)
            Spacer(Modifier.size(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                VaporText(
                    text = spec.title,
                    style = VaporType.BodySmall,
                    color = VaporColors.OnSurface,
                    maxLines = 1,
                )
                Spacer(Modifier.height(3.dp))
                VaporText(
                    text = spec.subtitle,
                    style = VaporType.Caption,
                    color = VaporColors.OnSurfaceVariant,
                    maxLines = 2,
                )
                Spacer(Modifier.height(3.dp))
                VaporText(
                    text = engineStatusText(spec, status),
                    style = VaporType.Caption,
                    color = engineStatusColor(status),
                    maxLines = 1,
                )
            }
            Spacer(Modifier.size(6.dp))
            when (status) {
                ResourceStatus.NotDownloaded -> VaporTextButton(text = "下载", onClick = onDownload)
                is ResourceStatus.Downloading -> VaporTextButton(text = "取消", onClick = onCancel)
                ResourceStatus.Installing -> VaporText(
                    text = "安装中",
                    modifier = Modifier.padding(horizontal = 8.dp),
                    style = VaporType.Caption,
                    color = VaporColors.OnSurfaceVariant,
                )
                ResourceStatus.Ready -> when {
                    selected -> VaporIcon(
                        imageVector = VaporIcons.Check,
                        contentDescription = VaporI18n.localize("已选用"),
                        tint = VaporColors.Success,
                        modifier = Modifier.size(20.dp),
                    )
                    else -> VaporTextButton(text = "选用", onClick = onSelect)
                }
                is ResourceStatus.Failed -> VaporTextButton(text = "重试", onClick = onDownload)
            }
        }
        if (status is ResourceStatus.Downloading) {
            Spacer(Modifier.height(8.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(3.dp)
                    .background(VaporColors.SurfaceContainerHighest),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(status.progress.coerceIn(0f, 1f))
                        .height(3.dp)
                        .background(VaporColors.Primary),
                )
            }
        }
    }
}

@Composable
private fun RadioMark(selected: Boolean, size: Dp = 20.dp) {
    Box(
        modifier = Modifier
            .size(size)
            .border(1.5.dp, if (selected) VaporColors.Primary else VaporColors.Outline, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        if (selected) {
            Box(
                modifier = Modifier
                    .size(size / 2)
                    .background(VaporColors.Primary, CircleShape),
            )
        }
    }
}

@Composable
private fun EngineTag(text: String) {
    VaporText(
        text = text,
        modifier = Modifier
            .background(VaporColors.Primary.copy(alpha = 0.14f))
            .padding(horizontal = 6.dp, vertical = 2.dp),
        style = VaporType.Caption,
        color = VaporColors.Primary,
        maxLines = 2,
    )
}

private fun engineStatusText(spec: VoiceModelSpec, status: ResourceStatus): String = when (status) {
    ResourceStatus.NotDownloaded -> "${spec.sizeLabel} · 未下载"
    is ResourceStatus.Downloading ->
        "下载中 ${(status.progress * 100).toInt().coerceIn(0, 100)}% · ${formatBytes(status.downloadedBytes)} / ${formatBytes(status.totalBytes)}"
    ResourceStatus.Installing -> "正在校验…"
    ResourceStatus.Ready -> "已下载 · ${spec.sizeLabel}"
    is ResourceStatus.Failed -> "下载失败：${status.message}"
}

@Composable
private fun engineStatusColor(status: ResourceStatus) = when (status) {
    ResourceStatus.Ready -> VaporColors.Primary
    is ResourceStatus.Downloading -> VaporColors.Primary
    ResourceStatus.Installing -> VaporColors.Primary
    is ResourceStatus.Failed -> VaporColors.Error
    ResourceStatus.NotDownloaded -> VaporColors.TextTertiary
}

/** Kokoro 中文女声选择：55 种中文女声（zf_001..zf_099）按每组 8 个分页，点一下选中并自动试听。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun KokoroVoiceCard(
    speaker: Int,
    ready: Boolean,
    onPick: (Int) -> Unit,
) {
    val first = VoiceModels.KOKORO_FEMALE_SIDS.first
    val total = VoiceModels.KOKORO_FEMALE_SIDS.count()
    val pageSize = 8
    val pageCount = (total + pageSize - 1) / pageSize
    val currentOrdinal = (speaker - first).coerceIn(0, total - 1)
    var page by remember(pageCount) { mutableIntStateOf((currentOrdinal / pageSize).coerceIn(0, pageCount - 1)) }
    val pageStart = page * pageSize
    val sids = VoiceModels.KOKORO_FEMALE_SIDS.drop(pageStart).take(pageSize)

    SettingsCard(contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            VaporIcon(
                imageVector = VaporGhostIcons.Sparkle,
                contentDescription = null,
                tint = VaporColors.Primary,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.size(8.dp))
            VaporText(
                text = "中文女声 · $total 种可选",
                modifier = Modifier.weight(1f),
                style = VaporType.BodySmall,
                color = VaporColors.OnSurface,
            )
            VaporText(
                text = "女声 ${"%02d".format(currentOrdinal + 1)} / $total",
                style = VaporType.Caption,
                color = VaporColors.OnSurfaceVariant,
            )
        }
        Spacer(Modifier.height(8.dp))
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            sids.forEachIndexed { idx, sid ->
                val ordinal = pageStart + idx
                VaporChip(
                    text = "女声 ${"%02d".format(ordinal + 1)}",
                    selected = sid == speaker,
                    onClick = { onPick(sid) },
                    small = true,
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (page > 0) {
                VaporTextButton(text = "上一组", onClick = { page -= 1 })
            }
            Spacer(Modifier.weight(1f))
            VaporText(
                text = "第 ${page + 1} / $pageCount 组",
                style = VaporType.Caption,
                color = VaporColors.TextTertiary,
            )
            Spacer(Modifier.weight(1f))
            if (page < pageCount - 1) {
                VaporTextButton(text = "下一组", onClick = { page += 1 })
            }
        }
    }
}

private val ZONOS3_QUICK_PICKS = listOf(5, 20, 18, 1, 3, 24, 21)

/**
 * ZONOS3-Mini 音色选择：常用快捷芯片 + 搜索 + 语种 / 性别筛选 + 按语种分组的 27 个音色全量列表，
 * 每行独立试听（点一下选中并试听，再点停止）。未就绪时只选择、不试听。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Zonos3VoiceCard(
    speaker: Int,
    ready: Boolean,
    speaking: Boolean,
    onPick: (Int) -> Unit,
    onStop: () -> Unit,
) {
    val voices = VoiceModels.ZONOS3_VOICES
    val safeSpeaker = speaker.coerceIn(0, (voices.size - 1).coerceAtLeast(0))
    val currentInfo = Zonos3VoiceLabels.info(safeSpeaker)
    var query by remember { mutableStateOf("") }
    var languageFilter by remember { mutableStateOf("all") }
    var expanded by remember { mutableStateOf(false) }
    var previewing by remember { mutableIntStateOf(-1) }

    // 朗读结束（或被别的朗读顶掉）后收起行内「停止」态。
    LaunchedEffect(speaking) { if (!speaking) previewing = -1 }

    val visible = remember(query, languageFilter) {
        Zonos3VoiceLabels.ALL.filter { info ->
            info.index in voices.indices &&
                Zonos3VoiceLabels.matches(info, query) &&
                Zonos3VoiceLabels.matchesLanguage(info, languageFilter)
        }
    }

    fun pick(index: Int) {
        if (speaking && previewing == index) {
            previewing = -1
            onStop()
        } else {
            previewing = index
            onPick(index)
        }
    }

    SettingsCard(contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            VaporIcon(
                imageVector = VaporGhostIcons.Sparkle,
                contentDescription = null,
                tint = VaporColors.Primary,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.size(8.dp))
            VaporText(
                text = "ZONOS3-Mini 音色",
                modifier = Modifier.weight(1f),
                style = VaporType.BodySmall,
                color = VaporColors.OnSurface,
            )
            VaporText(
                text = currentInfo?.let { Zonos3VoiceLabels.displayName(it) } ?: "默认",
                style = VaporType.Caption,
                color = VaporColors.OnSurfaceVariant,
                maxLines = 1,
            )
        }

        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            RadioMark(selected = true, size = 16.dp)
            Spacer(Modifier.size(8.dp))
            Column(modifier = Modifier.weight(1f)) {
                VaporText(
                    text = currentInfo?.let { Zonos3VoiceLabels.displayNameWithAlias(it) } ?: "默认音色",
                    style = VaporType.BodySmall,
                    color = VaporColors.OnSurface,
                    maxLines = 1,
                )
                VaporText(
                    text = currentInfo?.let { Zonos3VoiceLabels.displaySummary(it) }.orEmpty(),
                    style = VaporType.Caption,
                    color = VaporColors.OnSurfaceVariant,
                    maxLines = 1,
                )
            }
            if (ready) {
                VaporTextButton(
                    text = if (speaking && previewing == safeSpeaker) "停止" else "试听",
                    onClick = { pick(safeSpeaker) },
                )
            }
        }

        Spacer(Modifier.height(8.dp))
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            ZONOS3_QUICK_PICKS.forEach { index ->
                if (index in voices.indices) {
                    val info = Zonos3VoiceLabels.info(index) ?: return@forEach
                    VaporChip(
                        text = "${Zonos3VoiceLabels.displayName(info)} · ${Zonos3VoiceLabels.displayStyle(info)}",
                        selected = safeSpeaker == index,
                        onClick = { pick(index) },
                        small = true,
                    )
                }
            }
        }

        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            VaporText(
                text = if (expanded) "匹配 ${visible.size} / ${voices.size}" else "共 ${voices.size} 种音色",
                modifier = Modifier.weight(1f),
                style = VaporType.Caption,
                color = VaporColors.OnSurfaceVariant,
            )
            VaporTextButton(text = if (expanded) "收起" else "全部音色", onClick = { expanded = !expanded })
        }
        if (expanded) {
            Spacer(Modifier.height(4.dp))
            VaporSearchField(
                value = query,
                onValueChange = { query = it },
                placeholder = "搜索音色 / 语种 / 风格",
            )
            Spacer(Modifier.height(6.dp))
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                listOf("all" to "全部", "zh" to "中文", "en" to "英语", "other" to "其他语种").forEach { (key, label) ->
                    VaporChip(
                        text = label,
                        selected = languageFilter == key,
                        onClick = { languageFilter = key },
                        small = true,
                    )
                }
            }
            if (visible.isEmpty()) {
                VaporText(
                    text = "没有匹配的音色",
                    modifier = Modifier.padding(vertical = 8.dp),
                    style = VaporType.Caption,
                    color = VaporColors.TextTertiary,
                )
            } else {
                Zonos3VoiceLabels.LANGUAGE_ORDER.forEach { code ->
                    val group = visible.filter { it.languageCode == code }
                    if (group.isNotEmpty()) {
                        VaporText(
                            text = "${Zonos3VoiceLabels.localizedLanguageLabel(code)} · ${group.size}",
                            modifier = Modifier.padding(top = 8.dp, bottom = 4.dp),
                            style = VaporType.Caption,
                            color = VaporColors.TextTertiary,
                        )
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            group.forEach { info ->
                                Zonos3VoiceRow(
                                    info = info,
                                    selected = info.index == safeSpeaker,
                                    playing = speaking && previewing == info.index,
                                    onClick = { pick(info.index) },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Zonos3VoiceRow(
    info: Zonos3VoiceLabels.Info,
    selected: Boolean,
    playing: Boolean,
    onClick: () -> Unit,
) {
    val interaction = rememberVaporInteractionSource()
    val playInteraction = rememberVaporInteractionSource()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(VaporCorners.Soft)
            .background(if (selected) VaporColors.Primary.copy(alpha = 0.12f) else VaporColors.Surface1)
            .border(
                1.dp,
                if (selected) VaporColors.Primary.copy(alpha = 0.55f) else VaporColors.ComposerBorder,
                VaporCorners.Soft,
            )
            .vaporPressOverlay(interaction)
            .vaporClickable(interaction, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                VaporText(
                    text = Zonos3VoiceLabels.displayName(info),
                    style = VaporType.BodySmall,
                    color = VaporColors.OnSurface,
                    maxLines = 1,
                )
                if (!VaporI18n.isEnglish()) {
                    Spacer(Modifier.size(6.dp))
                    VaporText(
                        text = info.alias,
                        style = VaporType.Caption,
                        color = VaporColors.OnSurfaceVariant,
                        maxLines = 1,
                    )
                }
                if (selected) {
                    Spacer(Modifier.size(6.dp))
                    RadioMark(selected = true, size = 14.dp)
                }
            }
            VaporText(
                text = Zonos3VoiceLabels.displaySummary(info),
                style = VaporType.Caption,
                color = VaporColors.TextTertiary,
                maxLines = 1,
            )
        }
        Spacer(Modifier.size(8.dp))
        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(CircleShape)
                .background(if (playing) VaporColors.Primary.copy(alpha = 0.16f) else VaporColors.SurfaceContainerHigh)
                .vaporPressOverlay(playInteraction)
                .vaporClickable(playInteraction, onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            VaporIcon(
                imageVector = if (playing) Icons.Outlined.Stop else Icons.Outlined.PlayArrow,
                contentDescription = VaporI18n.localize(if (playing) "停止试听" else "试听"),
                modifier = Modifier.size(18.dp),
                tint = if (playing) VaporColors.Primary else VaporColors.OnSurfaceVariant,
            )
        }
    }
}

/** ZONOS3-Mini 合成调校：常用两项直接展开，其余高级参数折叠，改完下一次合成立即生效。 */
@Composable
private fun Zonos3TuningCard(
    tuning: Zonos3Tuning,
    onChange: (Zonos3Tuning) -> Unit,
) {
    val t = tuning.normalized()
    var advanced by remember { mutableStateOf(false) }
    SettingsCard(contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            VaporIcon(
                imageVector = VaporGhostIcons.Tune,
                contentDescription = null,
                tint = VaporColors.Primary,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.size(8.dp))
            VaporText(
                text = "ZONOS3-Mini 调校",
                modifier = Modifier.weight(1f),
                style = VaporType.BodySmall,
                color = VaporColors.OnSurface,
            )
            if (!t.isDefault) {
                VaporTextButton(text = "恢复默认", onClick = { onChange(Zonos3Tuning()) })
            }
            VaporTextButton(text = if (advanced) "收起" else "更多", onClick = { advanced = !advanced })
        }

        Zonos3TuningSlider(
            title = "表现力 · 温度",
            valueText = "%.2f".format(t.temperature),
            value = t.temperature,
            range = Zonos3Tuning.MIN_TEMPERATURE..Zonos3Tuning.MAX_TEMPERATURE,
            onValue = { onChange(t.copy(temperature = it)) },
        )
        Zonos3TuningSlider(
            title = "重复惩罚",
            valueText = "%.2f".format(t.repetitionPenalty),
            value = t.repetitionPenalty,
            range = Zonos3Tuning.MIN_REPETITION_PENALTY..Zonos3Tuning.MAX_REPETITION_PENALTY,
            onValue = { onChange(t.copy(repetitionPenalty = it)) },
        )

        if (advanced) {
            Zonos3TuningSlider(
                title = "核采样 · Top-P",
                valueText = "%.2f".format(t.topP),
                value = t.topP,
                range = Zonos3Tuning.MIN_TOP_P..Zonos3Tuning.MAX_TOP_P,
                onValue = { onChange(t.copy(topP = it)) },
            )
            Zonos3TuningSlider(
                title = "候选词数 · Top-K",
                valueText = if (t.topK == 0) VaporI18n.t("关闭", "Off") else t.topK.toString(),
                value = t.topK.toFloat(),
                range = Zonos3Tuning.MIN_TOP_K.toFloat()..Zonos3Tuning.MAX_TOP_K.toFloat(),
                onValue = { onChange(t.copy(topK = it.roundToInt())) },
            )
            Zonos3TuningSlider(
                title = "音色贴合度 · CFG",
                valueText = "%.2f".format(t.speakerCfgScale),
                value = t.speakerCfgScale,
                range = Zonos3Tuning.MIN_SPEAKER_CFG..Zonos3Tuning.MAX_SPEAKER_CFG,
                onValue = { onChange(t.copy(speakerCfgScale = it)) },
            )
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                VaporText(
                    text = "随机种子",
                    modifier = Modifier.weight(1f),
                    style = VaporType.BodySmall,
                    color = VaporColors.OnSurface,
                )
                VaporText(
                    text = if (t.seed >= 0) "固定" else "每次随机",
                    style = VaporType.Caption,
                    color = VaporColors.OnSurfaceVariant,
                )
            }
            Spacer(Modifier.height(6.dp))
            VaporTextField(
                value = if (t.seed >= 0) t.seed.toString() else "",
                onValueChange = { raw ->
                    val digits = raw.filter { it.isDigit() }.take(10)
                    val parsed = digits.toLongOrNull()
                    val next = if (parsed == null) {
                        Zonos3Tuning.RANDOM_SEED
                    } else {
                        parsed.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                    }
                    onChange(t.copy(seed = next))
                },
                placeholder = "留空随机，填数字固定",
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            )
        }
    }
}

@Composable
private fun Zonos3TuningSlider(
    title: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onValue: (Float) -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth().padding(top = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            VaporText(
                text = title,
                modifier = Modifier.weight(1f),
                style = VaporType.BodySmall,
                color = VaporColors.OnSurface,
            )
            VaporText(
                text = valueText,
                style = VaporType.Caption,
                color = VaporColors.OnSurfaceVariant,
            )
        }
        VaporSlider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = onValue,
            valueRange = range,
        )
    }
}

@Composable
private fun VitsSpeakerCard(
    speaker: Int,
    speakerCount: Int,
    onSpeakerChange: (Float) -> Unit,
    title: String = "VITS 音色编号",
) {
    SettingsCard(contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            VaporText(
                text = title,
                modifier = Modifier.weight(1f),
                style = VaporType.BodySmall,
                color = VaporColors.OnSurface,
            )
            VaporText(
                text = "${speaker + 1} / $speakerCount",
                style = VaporType.Caption,
                color = VaporColors.OnSurfaceVariant,
            )
        }
        Spacer(Modifier.height(6.dp))
        VaporSlider(
            value = speaker.toFloat(),
            onValueChange = onSpeakerChange,
            valueRange = 0f..(speakerCount - 1).coerceAtLeast(1).toFloat(),
        )
    }
}

private fun engineShortName(spec: VoiceModelSpec): String = when (spec.id) {
        VoiceModels.KOKORO_TTS_ID -> "Kokoro"
        VoiceModels.ZONOS3_TTS_ID -> "ZONOS3-Mini"
        else -> "VITS"
    }

private fun previewSample(modelId: String, userPackage: TtsModelPackage?): String = when {
    userPackage != null -> {
        val langs = userPackage.supportedLanguages
        when {
            "ja" in langs && "zh" !in langs -> "こんにちは、Vaporです。"
            "en" in langs && "zh" !in langs -> "Hello, I'm Vapor."
            else -> "你好呀，我是 Vapor，很高兴认识你。"
        }
    }
    modelId == VoiceModels.KOKORO_TTS_ID || modelId == VoiceModels.ZONOS3_TTS_ID ->
        "你好呀，我是 Vapor，很高兴认识你。"
    else -> "你好，我是 Vapor。"
}
