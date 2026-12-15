package com.esp32s3.car.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.esp32s3.car.audio.BuzzerNote
import com.esp32s3.car.audio.BuzzerTextParser
import com.esp32s3.car.protocol.BuzzerImportState
import com.esp32s3.car.protocol.BuzzerStreamState
import com.esp32s3.car.protocol.CachedFirmwareMeta
import com.esp32s3.car.protocol.CarNetworkClient
import com.esp32s3.car.protocol.CarProtocolConfig
import com.esp32s3.car.protocol.DriveModePreset
import com.esp32s3.car.protocol.MatrixPresets
import com.esp32s3.car.protocol.SafetyState
import com.esp32s3.car.protocol.SongListState
import com.esp32s3.car.protocol.TelemetryState
import com.esp32s3.car.protocol.UpdateManifest
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Neo-Tokyo Mecha 4-Tab 独立工作台抽屉：
 * - 平板横屏：宽 608dp，左侧 90dp 纵向 4-Tab 轨道 + 右侧内容区
 * - 手机横屏：宽 95% 全覆盖，取消左侧栏，改顶部 44dp 横向 4-Tab 栏
 * - Tab 0 灯效配色 / Tab 1 4×18 尾灯灯语 / Tab 2 外设音乐 / Tab 3 诊断·主题·OTA·黑匣子
 */
@Composable
fun RightControlDrawer(
    modifier: Modifier,
    palette: CockpitPalette,
    telemetry: TelemetryState,
    activeTab: Int,
    simLayer: Int,
    lightMode: Int,
    lightBright: Int,
    customColorHex: String,
    customPattern: Int,
    customSpeed: Int,
    matrixRows: List<String>,
    matrixColorHex: String,
    matrixEnabled: Boolean,
    pivotCenter: Int,
    fanDuty: Int,
    tsmGain: Int,
    torqueFrontPct: Int,
    onTabSelect: (Int) -> Unit,
    onSimLayerSelect: (Int) -> Unit,
    onLightChange: (mode: Int?, bright: Int, colorHex: String, pattern: Int, speed: Int) -> Unit,
    onApplyRecommendedLighting: () -> Unit,
    onSaveLightingAsDefault: () -> Unit,
    modeLightBinds: List<Int>,
    onBindModeLight: (driveMode: Int, lightMode: Int) -> Unit,
    modePalettes: Map<Int, List<String>> = emptyMap(),
    onModePalette: (
        mode: Int?,
        bg: String?,
        primary: String?,
        secondary: String?,
        reset: Boolean,
        persist: Boolean
    ) -> Unit = { _, _, _, _, _, _ -> },
    onMatrixPreset: (String) -> Unit,
    onMatrixToggleCell: (Int, Int) -> Unit,
    onMatrixApplyCustom: (enable: Boolean, colorHex: String, rows: List<String>) -> Unit,
    onSelectPivot: (Int) -> Unit,
    onHornShort: () -> Unit,
    onHornLong: () -> Unit,
    onHornWarn: () -> Unit,
    onPlaySong: () -> Unit,
    onPlayBuzzerSeq: (List<Pair<Int, Int>>) -> Unit,
    buzzerImport: BuzzerImportState = BuzzerImportState(),
    buzzerStream: BuzzerStreamState = BuzzerStreamState(),
    onImportMidi: () -> Unit = {},
    onPickMidiTrack: (Int) -> Unit = {},
    onPreviewBuzzer: (List<BuzzerNote>) -> Unit = {},
    onStopBuzzerPreview: () -> Unit = {},
    onSendBuzzerStream: (List<BuzzerNote>) -> Unit = {},
    onSendBuzzerAbort: () -> Unit = {},
    songList: SongListState = SongListState(),
    onSongSave: (Int, String, List<BuzzerNote>) -> Unit = { _, _, _ -> },
    onSongPlay: (Int) -> Unit = {},
    onSongDelete: (Int) -> Unit = {},
    onSongRefresh: () -> Unit = {},
    onFanChange: (Int) -> Unit,
    onTsmChange: (Int) -> Unit,
    onTorqueChange: (Int) -> Unit,
    onHeadlessZero: () -> Unit,
    otaStatusText: String,
    otaProgressPct: Int,
    appUpdateStatusText: String,
    appUpdateProgressPct: Int,
    latestManifest: UpdateManifest?,
    cachedFirmware: CachedFirmwareMeta?,
    useUpdateMirror: Boolean,
    manifestUrl: String,
    onManifestUrlChange: (String) -> Unit,
    onToggleUpdateMirror: (Boolean) -> Unit,
    onGyroCal: () -> Unit,
    onUpdateCredentials: (newPin: String, newApPass: String) -> Unit,
    onSelectFirmwareBin: () -> Unit,
    onSelectFirmwareMeta: () -> Unit,
    onStartFirmwareOta: () -> Unit,
    onCheckAppUpdate: () -> Unit,
    onInstallAppUpdate: () -> Unit,
    onCacheFirmware: () -> Unit,
    onStartCachedFirmwareOta: () -> Unit,
    onOpenNetworkSettings: () -> Unit,
    onUseCachedFirmware: () -> Unit,
    onClose: () -> Unit,
    turnMode: Int = 0,
    touchBrake: Boolean = false,
    touchHandbrake: Boolean = false,
    estopActive: Boolean = false,
    // ---- Neo-Tokyo Mecha 扩展参数（带默认值保持兼容） ----
    isPhone: Boolean = false,
    mechaThemeId: String = "acid",
    onSelectMechaTheme: (String) -> Unit = {},
    fxLite: Boolean = false,
    onToggleFxLite: (Boolean) -> Unit = {},
    safetyEvents: List<SafetyEventEntry> = emptyList(),
    haptics: MechaHaptics? = null,
) {
    val tabIndex = activeTab.coerceIn(0, 3)
    val tabMeta = listOf(
        "MOD-01 // LIGHTING & WYSIWYG PALETTE",
        "MOD-02 // 4×18 TAIL LED MATRIX EDITOR",
        "MOD-03 // PERIPHERALS, TSM & MIDI BUZZER",
        "MOD-04 // HARDWARE DIAG, THEME & DUAL OTA",
    )
    val tabDefs = listOf(
        "💡" to "灯效",
        "▦" to "尾灯灯语",
        "🎛" to "外设音乐",
        "🩺" to "诊断OTA",
    )
    val tabPhoneShort = listOf("💡 灯效", "▦ 尾灯", "🎛 外设", "🩺 诊断")

    // 抽屉顶栏 ✓ ACK 确认徽章（1.7s 自动收回）+ 卡片绿边确认脉冲
    var ackText by remember { mutableStateOf<String?>(null) }
    var ackStamp by remember { mutableLongStateOf(0L) }
    var ackFlashActive by remember { mutableStateOf(false) }
    fun triggerAck(msg: String) {
        haptics?.click()
        ackText = msg
        ackStamp = System.currentTimeMillis()
        ackFlashActive = true
    }
    LaunchedEffect(ackStamp) {
        if (ackStamp == 0L) return@LaunchedEffect
        val target = ackStamp
        delay(480)
        if (ackStamp == target) ackFlashActive = false
        delay(MechaMotion.DRAWER_ACK_AUTO_HIDE_MS - 480)
        if (ackStamp == target) ackText = null
    }

    val drawerInf = rememberInfiniteTransition(label = "wbInf")
    val wbHazardState = drawerInf.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(2400, easing = LinearEasing), RepeatMode.Restart),
        label = "wbHazard",
    )
    val leftEdgeColor by animateColorAsState(
        targetValue = if (ackFlashActive) MechaSafetyColors.Ok else palette.accent,
        animationSpec = tween(260),
        label = "wbEdge",
    )

    // 4-Tab 独立状态提升（切换 Tab 不丢编辑草稿）
    var detailMode by remember { mutableStateOf<Int?>(null) }
    var buzzerDraftText by remember { mutableStateOf("1 2 3 5 | 6 5 3 -") }
    var songNameDraft by remember { mutableStateOf("自定义曲目") }
    var selectedSongSlot by remember { mutableIntStateOf(1) }
    var matrixPaintMode by remember { mutableIntStateOf(1) } // 1=画笔, 0=橡皮
    var matrixWaveCol by remember { mutableIntStateOf(-1) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(buzzerImport.csv) {
        if (!buzzerImport.csv.isNullOrBlank()) {
            buzzerDraftText = buzzerImport.csv
        }
    }

    // 1:1 HTML .workbench 形态：平板为「左 90dp 全高导航轨(底部沉底✕收起) + 右 wb-main」；手机为「顶部 44dp 横排导航+✕收起 + 下 wb-main」
    Row(
        modifier = modifier
            .background(Color(0xF70A0D12))
            .border(1.dp, MechaSurfaces.BorderDim)
    ) {
        // 左侧 2.5dp 亮霓虹机甲边条（操作 ACK 时瞬时绿边扫光）
        Box(modifier = Modifier.width(2.5.dp).fillMaxHeight().background(leftEdgeColor))

        if (!isPhone) {
            // 平板左侧 90dp 纵向导航轨（4 个图标+文字 Tab + 底部沉底 ✕ 收起）
            Column(
                modifier = Modifier
                    .width(90.dp)
                    .fillMaxHeight()
                    .background(Color(0xFF06080B))
                    .border(1.dp, MechaSurfaces.BorderDim)
                    .padding(horizontal = 7.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                tabDefs.forEachIndexed { idx, (icon, label) ->
                    val selected = idx == tabIndex
                    val shape = MechaChamferShape(5.dp)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(60.dp)
                            .clip(shape)
                            .background(if (selected) palette.accent else Color(0xFF121721))
                            .border(1.dp, if (selected) palette.accent else Color(0x18FFFFFF), shape)
                            .clickable { onTabSelect(idx) },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .width(3.dp)
                                .height(if (selected) 36.dp else 14.dp)
                                .background(if (selected) Color(0xFF060709) else palette.accent.copy(alpha = 0.25f))
                        )
                        Column(
                            modifier = Modifier.weight(1f),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                        ) {
                            Text(icon, fontSize = 14.sp)
                            Text(
                                text = label,
                                color = if (selected) palette.onAccent else MechaSurfaces.TextSub,
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.ExtraBold,
                                maxLines = 1,
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.weight(1f))
                // 沉底 ✕ 收起按钮（1:1 HTML `.wb-close { margin-top: auto; height: 42px; }`）
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(42.dp)
                        .clip(MechaChamferShape(5.dp))
                        .background(MechaSurfaces.Elevated)
                        .border(1.dp, MechaSurfaces.BorderMid, MechaChamferShape(5.dp))
                        .clickable(onClick = onClose),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("✕ 收起", color = palette.textPrimary, fontSize = 11.5.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.ExtraBold)
                }
            }
        }

        // 右侧 wb-main（手机时先放顶部 44dp 横排导航 + ✕ 收起，再放 24/30dp MOD 顶栏与动画切换内容区）
        Column(modifier = Modifier.weight(1f).fillMaxHeight()) {
            if (isPhone) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(44.dp)
                        .background(Color(0xFF06080B))
                        .border(1.dp, MechaSurfaces.BorderDim)
                        .padding(horizontal = 8.dp, vertical = 5.dp),
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    tabPhoneShort.forEachIndexed { idx, label ->
                        val selected = idx == tabIndex
                        val shape = MechaChamferShape(4.dp)
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(34.dp)
                                .clip(shape)
                                .background(if (selected) palette.accent else MechaSurfaces.Panel)
                                .border(1.dp, if (selected) palette.accent else MechaSurfaces.BorderDim, shape)
                                .clickable { onTabSelect(idx) },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = label,
                                color = if (selected) palette.onAccent else MechaSurfaces.TextSub,
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.ExtraBold,
                                maxLines = 1,
                            )
                        }
                    }
                    Box(
                        modifier = Modifier
                            .height(34.dp)
                            .clip(MechaChamferShape(4.dp))
                            .background(MechaSurfaces.Elevated)
                            .border(1.dp, MechaSurfaces.BorderMid, MechaChamferShape(4.dp))
                            .clickable(onClick = onClose)
                            .padding(horizontal = 10.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("✕ 收起", color = palette.textPrimary, fontSize = 11.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
                    }
                }
            }

            // MOD-01..04 30dp/24dp 机甲斜纹顶栏（仅 Canvas draw 阶段读动画值，0 重组）+ ✓ ACK 徽章
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(if (isPhone) 26.dp else 32.dp)
                    .background(Color(0xFF070A0F))
                    .border(1.dp, palette.accent.copy(alpha = 0.35f))
            ) {
                Canvas(modifier = Modifier.matchParentSize()) {
                    val step = 12f * density
                    val off = if (fxLite) 0f else (wbHazardState.value * step)
                    val startX = size.width - 120f * density
                    var x = startX + off
                    while (x < size.width + size.height + step) {
                        drawLine(palette.accent.copy(alpha = 0.22f), Offset(x, 0f), Offset(x - size.height, size.height), 5f)
                        x += step
                    }
                }
                Row(
                    modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    AnimatedContent(
                        targetState = tabMeta[tabIndex],
                        transitionSpec = {
                            (fadeIn(tween(220)) + slideInHorizontally { 20 }) togetherWith fadeOut(tween(120))
                        },
                        label = "wbTitleSlide",
                    ) { title ->
                        Text(
                            text = title,
                            color = palette.accent,
                            fontSize = if (isPhone) 9.5.sp else 10.5.sp,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Black,
                            letterSpacing = 0.7.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    AnimatedVisibility(
                        visible = ackText != null,
                        enter = fadeIn(tween(200)) + scaleIn(initialScale = 0.88f) + slideInHorizontally { 18 },
                        exit = fadeOut(tween(180)) + slideOutHorizontally { 12 },
                    ) {
                        Box(
                            modifier = Modifier
                                .clip(MechaChamferShape(4.dp))
                                .background(MechaSafetyColors.Ok.copy(alpha = 0.20f))
                                .border(1.dp, MechaSafetyColors.Ok, MechaChamferShape(4.dp))
                                .padding(horizontal = 8.dp, vertical = 2.dp),
                        ) {
                            Text(
                                text = "✓ ${ackText.orEmpty()}",
                                color = MechaSafetyColors.Ok,
                                fontSize = 10.sp,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Black,
                            )
                        }
                    }
                }
            }

            // 4-Tab 内容区：切 Tab 带上浮渐入动效（1:1 `cardStaggerIn`）
            AnimatedContent(
                targetState = tabIndex,
                transitionSpec = {
                    (fadeIn(tween(240)) + slideInVertically { 18 }) togetherWith fadeOut(tween(130))
                },
                modifier = Modifier.weight(1f).fillMaxWidth(),
                label = "wbTabContent",
            ) { currentTab ->
                when (currentTab) {
                        0 -> LightingWorkbenchTab(
                            palette = palette,
                            telemetry = telemetry,
                            lightMode = lightMode,
                            lightBright = lightBright,
                            customColorHex = customColorHex,
                            customPattern = customPattern,
                            customSpeed = customSpeed,
                            modeLightBinds = modeLightBinds,
                            modePalettes = modePalettes,
                            detailMode = detailMode,
                            onDetailModeChange = { detailMode = it },
                            turnMode = turnMode,
                            touchBrake = touchBrake,
                            touchHandbrake = touchHandbrake,
                            estopActive = estopActive,
                            onLightChange = { m, b, c, p, s ->
                                onLightChange(m, b, c, p, s)
                                triggerAck("灯效已下发")
                            },
                            onApplyRecommendedLighting = {
                                onApplyRecommendedLighting()
                                triggerAck("已应用推荐")
                            },
                            onSaveLightingAsDefault = {
                                onSaveLightingAsDefault()
                                triggerAck("已存默认 NVS")
                            },
                            onBindModeLight = { dm, lm ->
                                onBindModeLight(dm, lm)
                                triggerAck("模式绑定已保存")
                            },
                            onModePalette = { m, bg, pri, sec, reset, persist ->
                                onModePalette(m, bg, pri, sec, reset, persist)
                                triggerAck(if (persist) "配色已存 NVS" else if (reset) "已恢复出厂" else "配色预览")
                            },
                        )

                        1 -> MatrixWorkbenchTab(
                            palette = palette,
                            matrixRows = matrixRows,
                            matrixColorHex = matrixColorHex,
                            matrixEnabled = matrixEnabled,
                            paintMode = matrixPaintMode,
                            waveCol = matrixWaveCol,
                            onPaintModeChange = { matrixPaintMode = it },
                            onMatrixPreset = { name ->
                                onMatrixPreset(name)
                                triggerAck("预设 $name")
                            },
                            onMatrixToggleCell = onMatrixToggleCell,
                            onMatrixApplyCustom = { enable, hex, rows ->
                                onMatrixApplyCustom(enable, hex, rows)
                                triggerAck(if (enable) "4×18 灯语已发送" else "灯语已关闭")
                                if (enable) {
                                    scope.launch {
                                        for (col in 0 until MatrixPresets.COLS) {
                                            matrixWaveCol = col
                                            delay(MechaMotion.MATRIX_WAVE_COL_STEP_MS)
                                        }
                                        matrixWaveCol = -1
                                    }
                                }
                            },
                        )

                        2 -> PeripheralsAudioWorkbenchTab(
                            palette = palette,
                            telemetry = telemetry,
                            fanDuty = fanDuty,
                            tsmGain = tsmGain,
                            torqueFrontPct = torqueFrontPct,
                            buzzerDraftText = buzzerDraftText,
                            onBuzzerDraftChange = { buzzerDraftText = it },
                            songNameDraft = songNameDraft,
                            onSongNameChange = { songNameDraft = it },
                            selectedSongSlot = selectedSongSlot,
                            onSelectSongSlot = { selectedSongSlot = it },
                            buzzerImport = buzzerImport,
                            buzzerStream = buzzerStream,
                            songList = songList,
                            onFanChange = { v -> onFanChange(v); triggerAck("风扇 $v%") },
                            onTsmChange = { v -> onTsmChange(v); triggerAck("TSM $v%") },
                            onTorqueChange = { v -> onTorqueChange(v); triggerAck("扭矩 F$v") },
                            onHornShort = { onHornShort(); triggerAck("短鸣") },
                            onHornLong = { onHornLong(); triggerAck("长鸣") },
                            onHornWarn = { onHornWarn(); triggerAck("警示音") },
                            onPlaySong = { onPlaySong(); triggerAck("播放《春日影》") },
                            onPlayBuzzerSeq = { seq -> onPlayBuzzerSeq(seq); triggerAck("序列已发") },
                            onImportMidi = onImportMidi,
                            onPickMidiTrack = onPickMidiTrack,
                            onPreviewBuzzer = onPreviewBuzzer,
                            onStopBuzzerPreview = onStopBuzzerPreview,
                            onSendBuzzerStream = { notes -> onSendBuzzerStream(notes); triggerAck("流式下发 ${notes.size} 音") },
                            onSendBuzzerAbort = { onSendBuzzerAbort(); triggerAck("已中止播放") },
                            onSongSave = { slot, name, notes -> onSongSave(slot, name, notes); triggerAck("存槽 #$slot") },
                            onSongPlay = { slot -> onSongPlay(slot); triggerAck("播槽 #$slot") },
                            onSongDelete = { slot -> onSongDelete(slot); triggerAck("删槽 #$slot") },
                            onSongRefresh = { onSongRefresh(); triggerAck("已刷新歌单") },
                        )

                        else -> DiagnosticsOtaWorkbenchTab(
                            palette = palette,
                            telemetry = telemetry,
                            mechaThemeId = mechaThemeId,
                            onSelectMechaTheme = { id -> onSelectMechaTheme(id); triggerAck("主题已切换") },
                            fxLite = fxLite,
                            onToggleFxLite = { lite -> onToggleFxLite(lite); triggerAck(if (lite) "省电精简" else "华丽全开") },
                            safetyEvents = safetyEvents,
                            otaStatusText = otaStatusText,
                            otaProgressPct = otaProgressPct,
                            appUpdateStatusText = appUpdateStatusText,
                            appUpdateProgressPct = appUpdateProgressPct,
                            latestManifest = latestManifest,
                            cachedFirmware = cachedFirmware,
                            useUpdateMirror = useUpdateMirror,
                            manifestUrl = manifestUrl,
                            onManifestUrlChange = onManifestUrlChange,
                            onToggleUpdateMirror = onToggleUpdateMirror,
                            onGyroCal = { onGyroCal(); triggerAck("IMU 校准已发") },
                            onUpdateCredentials = { pin, ap -> onUpdateCredentials(pin, ap); triggerAck("配对凭据已更新") },
                            onSelectFirmwareBin = onSelectFirmwareBin,
                            onSelectFirmwareMeta = onSelectFirmwareMeta,
                            onStartFirmwareOta = { onStartFirmwareOta(); triggerAck("离线 OTA 启动") },
                            onCheckAppUpdate = onCheckAppUpdate,
                            onInstallAppUpdate = onInstallAppUpdate,
                            onCacheFirmware = onCacheFirmware,
                            onStartCachedFirmwareOta = { onStartCachedFirmwareOta(); triggerAck("缓存 OTA 启动") },
                            onOpenNetworkSettings = onOpenNetworkSettings,
                            onUseCachedFirmware = onUseCachedFirmware,
                        )
                    }
            }
        }
    }
}

// ============================================================================
// Tab 0: 灯效与配色（一级列表 + 吸底操作条 + 二级 WYSIWYG 三槽调色页）
// ============================================================================

enum class LightPreviewState(val label: String, val color: Color) {
    FAULT("故障", LightingStateColors.fault),
    LOCKED("锁车", LightingStateColors.locked),
    LOW_BATTERY("低电", LightingStateColors.lowBattery),
    BRAKE("刹车", LightingStateColors.brake),
    HANDBRAKE("手刹", LightingStateColors.handbrake),
    SOFT_BRAKE("软刹", MechaSafetyColors.Warn),
    TURN("转向", LightingStateColors.turn),
    REVERSE("倒车", LightingStateColors.reverse),
    SLIP("侧滑", LightingStateColors.slip),
    FORWARD("前进", Color(0xFFC4A574)),
    STANDBY("待机", Color(0xFF8A8378)),
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LightingWorkbenchTab(
    palette: CockpitPalette,
    telemetry: TelemetryState,
    lightMode: Int,
    lightBright: Int,
    customColorHex: String,
    customPattern: Int,
    customSpeed: Int,
    modeLightBinds: List<Int>,
    modePalettes: Map<Int, List<String>>,
    detailMode: Int?,
    onDetailModeChange: (Int?) -> Unit,
    turnMode: Int,
    touchBrake: Boolean,
    touchHandbrake: Boolean,
    estopActive: Boolean,
    onLightChange: (mode: Int?, bright: Int, colorHex: String, pattern: Int, speed: Int) -> Unit,
    onApplyRecommendedLighting: () -> Unit,
    onSaveLightingAsDefault: () -> Unit,
    onBindModeLight: (driveMode: Int, lightMode: Int) -> Unit,
    onModePalette: (Int?, String?, String?, String?, Boolean, Boolean) -> Unit,
) {
    if (detailMode != null) {
        LightingDetailPage(
            palette = palette,
            safetyState = telemetry.safetyState,
            mode = detailMode,
            lightBright = lightBright,
            customColorHex = customColorHex,
            customPattern = customPattern,
            customSpeed = customSpeed,
            modePalettes = modePalettes,
            onBack = { onDetailModeChange(null) },
            onLightChange = onLightChange,
            onModePalette = onModePalette,
        )
        return
    }

    var previewOverride by remember { mutableStateOf<LightPreviewState?>(null) }
    var brightnessSlider by remember(lightBright) { mutableFloatStateOf(lightBright.toFloat()) }

    LaunchedEffect(previewOverride) {
        if (previewOverride != null) {
            delay(3000)
            previewOverride = null
        }
    }

    val autoState = when {
        telemetry.safetyState == SafetyState.FAULT_LATCHED || estopActive -> LightPreviewState.FAULT
        telemetry.safetyState == SafetyState.LOCKED -> LightPreviewState.LOCKED
        telemetry.vbat <= CarProtocolConfig.VBAT_WARN_TRIGGER -> LightPreviewState.LOW_BATTERY
        touchBrake -> LightPreviewState.BRAKE
        touchHandbrake -> LightPreviewState.HANDBRAKE
        telemetry.safetyState == SafetyState.SOFT_BRAKE -> LightPreviewState.SOFT_BRAKE
        turnMode != 0 -> LightPreviewState.TURN
        telemetry.wheelRpm.average() < -20.0 -> LightPreviewState.REVERSE
        abs(telemetry.yawRateDps) > 25f || abs(telemetry.slipEstDeg) > 8f -> LightPreviewState.SLIP
        telemetry.wheelRpm.average() > 20.0 -> LightPreviewState.FORWARD
        else -> LightPreviewState.STANDBY
    }
    val activePreview = previewOverride ?: autoState
    val curDraft = paletteDraftOf(modePalettes, lightMode)

    Column(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // 安全覆盖只读提示（契约必留）
            LightingSafetyOverrideNotice(safetyState = telemetry.safetyState)

            // 三区车灯实时模拟器
            TriZoneLedPreview(
                palette = palette,
                draft = curDraft,
                previewState = activePreview,
                modeName = CarProtocolConfig.LIGHT_MODE_NAMES.getOrElse(lightMode) { "模式 $lightMode" },
                bright = brightnessSlider.roundToInt(),
            )

            // 状态预览 chips（紧凑横向滚条，不占半屏）
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                MechaSmallChip(
                    label = "当前(${autoState.label})",
                    selected = previewOverride == null,
                    accent = palette.accent,
                    onAccent = palette.onAccent,
                    onClick = { previewOverride = null },
                )
                LightPreviewState.entries.forEach { st ->
                    MechaSmallChip(
                        label = st.label,
                        selected = previewOverride == st,
                        accent = st.color,
                        onAccent = Color(0xFF060709),
                        onClick = { previewOverride = st },
                    )
                }
            }

            // 3 模式灯效绑定（街道 / 常规 / AVCS）
            MechaCard(title = "模式默认灯效绑定（街道 / 常规 / AVCS）", palette = palette) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    DriveModePreset.VISIBLE_MODES.forEach { preset ->
                        val bound = modeLightBinds.getOrElse(preset.mode) { -1 }
                        val boundLabel = if (bound in 0..11) "#$bound" else "不绑定"
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 42.dp)
                                .clip(MechaChamferShape(4.dp))
                                .background(MechaSurfaces.Well)
                                .border(1.dp, MechaSurfaces.BorderMid, MechaChamferShape(4.dp))
                                .clickable {
                                    val next = if (bound >= 11) -1 else bound + 1
                                    onBindModeLight(preset.mode, next)
                                }
                                .padding(horizontal = 6.dp, vertical = 4.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = "${preset.mechaShortLabel()}: $boundLabel",
                                color = palette.textPrimary,
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }

            // 12 种灯效 2 列网格（点击即应用，点「调色」进二级 WYSIWYG 页）
            Text("12 模式灯效库（单击应用 · 点调色编辑三槽）", color = MechaSurfaces.TextSub, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
            CarProtocolConfig.LIGHT_MODE_NAMES.chunked(2).forEachIndexed { rowIdx, pair ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    pair.forEachIndexed { colIdx, name ->
                        val m = rowIdx * 2 + colIdx
                        val selected = m == lightMode
                        val d = paletteDraftOf(modePalettes, m)
                        val shape = MechaChamferShape(5.dp)
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 50.dp)
                                .clip(shape)
                                .background(if (selected) palette.accentSoft else Color(0xEB131924))
                                .border(if (selected) 1.5.dp else 1.dp, if (selected) palette.accent else Color(0x16FFFFFF), shape)
                                .clickable {
                                    onLightChange(m, brightnessSlider.roundToInt(), customColorHex, customPattern, customSpeed)
                                },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                modifier = Modifier
                                    .width(3.dp)
                                    .height(50.dp)
                                    .background(if (selected) palette.accent else Color(0x22FFFFFF))
                            )
                            Row(
                                modifier = Modifier.weight(1f).padding(horizontal = 8.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = name,
                                        color = if (selected) palette.accent else palette.textPrimary,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(3.dp), modifier = Modifier.padding(top = 3.dp)) {
                                        listOf(d.bg, d.primary, d.secondary).forEach { hex ->
                                            Box(
                                                modifier = Modifier
                                                    .size(9.dp)
                                                    .clip(CircleShape)
                                                    .background(MechaPalettes.parseHexColorOr(hex, Color.Black))
                                                    .border(0.5.dp, Color(0x66FFFFFF), CircleShape)
                                            )
                                        }
                                    }
                                }
                                Text(
                                    text = "调色 ›",
                                    color = palette.accent,
                                    fontSize = 10.sp,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier
                                        .clickable { onDetailModeChange(m) }
                                        .padding(horizontal = 4.dp, vertical = 6.dp),
                                )
                            }
                        }
                    }
                }
            }
        }

        // 吸底操作条：全局亮度 + [应用推荐] + [保存默认]
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(MechaSurfaces.Elevated)
                .border(1.dp, MechaSurfaces.BorderDim)
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("亮度 ${brightnessSlider.roundToInt()}", color = palette.textPrimary, fontSize = 11.sp, fontFamily = FontFamily.Monospace, modifier = Modifier.width(64.dp))
                Slider(
                    value = brightnessSlider,
                    onValueChange = { brightnessSlider = it },
                    onValueChangeFinished = {
                        onLightChange(null, brightnessSlider.roundToInt(), customColorHex, customPattern, customSpeed)
                    },
                    valueRange = 0f..255f,
                    modifier = Modifier.weight(1f).height(28.dp),
                    colors = SliderDefaults.colors(thumbColor = palette.accent, activeTrackColor = palette.accent),
                )
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                MechaActionButton("应用推荐", MechaSurfaces.Panel, palette.accent, Modifier.weight(1f), onApplyRecommendedLighting)
                MechaActionButton("保存默认", palette.accent, palette.onAccent, Modifier.weight(1f), onSaveLightingAsDefault)
            }
        }
    }
}

@Composable
private fun LightingSafetyOverrideNotice(safetyState: SafetyState) {
    val active = safetyState == SafetyState.LOCKED || safetyState == SafetyState.FAULT_LATCHED || safetyState == SafetyState.SOFT_BRAKE
    if (!active) return
    val col = when (safetyState) {
        SafetyState.FAULT_LATCHED -> MechaSafetyColors.Danger
        SafetyState.SOFT_BRAKE -> MechaSafetyColors.Warn
        else -> MechaSafetyColors.Locked
    }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MechaChamferShape(4.dp))
            .background(col.copy(alpha = 0.14f))
            .border(1.dp, col, MechaChamferShape(4.dp))
            .padding(horizontal = 10.dp, vertical = 6.dp),
    ) {
        Text(
            text = "安全覆盖中·设定保留（当前 ${safetyState.label} 优先接管车灯，解锁后自动恢复）",
            color = col,
            fontSize = 10.sp,
            fontFamily = FontFamily.Monospace,
        )
    }
}

@Composable
fun TriZoneLedPreview(
    palette: CockpitPalette,
    draft: PaletteDraft,
    previewState: LightPreviewState,
    modeName: String,
    bright: Int,
) {
    val bgC = MechaPalettes.parseHexColorOr(draft.bg, Color(0xFF0A1420))
    val priC = MechaPalettes.parseHexColorOr(draft.primary, palette.accent)
    val secC = MechaPalettes.parseHexColorOr(draft.secondary, palette.accent2)

    MechaCard(title = "TRI-ZONE LED PREVIEW // $modeName · 亮度 $bright", palette = palette, primaryHeader = true) {
        val isSafetyOverride = previewState != LightPreviewState.STANDBY && previewState != LightPreviewState.FORWARD
        val fCol = if (isSafetyOverride && previewState in listOf(LightPreviewState.FAULT, LightPreviewState.LOCKED)) previewState.color else priC
        val cCol = if (isSafetyOverride && previewState in listOf(LightPreviewState.FAULT, LightPreviewState.LOCKED)) previewState.color else bgC
        val rCol = if (isSafetyOverride) previewState.color else secC
        LedStripPreviewRow("前灯 1×16", 16, fCol)
        LedStripPreviewRow("底盘 2×16", 16, cCol)
        LedStripPreviewRow("尾灯 4×18", 18, rCol)
    }
}

@Composable
private fun LedStripPreviewRow(label: String, count: Int, color: Color) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(label, color = MechaSurfaces.TextSub, fontSize = 10.sp, fontFamily = FontFamily.Monospace, modifier = Modifier.width(56.dp))
        Row(
            modifier = Modifier.weight(1f),
            horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            for (i in 0 until count) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(8.dp)
                        .background(color)
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LightingDetailPage(
    palette: CockpitPalette,
    safetyState: SafetyState,
    mode: Int,
    lightBright: Int,
    customColorHex: String,
    customPattern: Int,
    customSpeed: Int,
    modePalettes: Map<Int, List<String>>,
    onBack: () -> Unit,
    onLightChange: (mode: Int?, bright: Int, colorHex: String, pattern: Int, speed: Int) -> Unit,
    onModePalette: (Int?, String?, String?, String?, Boolean, Boolean) -> Unit,
) {
    var draft by remember(mode, modePalettes) { mutableStateOf(paletteDraftOf(modePalettes, mode)) }
    var activeSlot by remember { mutableStateOf(PaletteSlot.PRIMARY) }
    var pat by remember(customPattern) { mutableIntStateOf(customPattern) }
    var spd by remember(customSpeed) { mutableIntStateOf(customSpeed) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            MechaSmallChip("‹ 返回列表", false, palette.accent, palette.onAccent, onBack)
            Text(
                text = CarProtocolConfig.LIGHT_MODE_NAMES.getOrElse(mode) { "模式 $mode" },
                color = palette.accent,
                fontSize = 13.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Black,
            )
        }

        LightingSafetyOverrideNotice(safetyState = safetyState)

        // 三槽选择器（背景 / 主色 / 副色）
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            PaletteSlot.ordered.forEach { slot ->
                val selected = slot == activeSlot
                val hex = draft.hexOf(slot)
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .height(42.dp)
                        .clip(MechaChamferShape(4.dp))
                        .background(if (selected) palette.accentSoft else MechaSurfaces.Elevated)
                        .border(1.dp, if (selected) palette.accent else MechaSurfaces.BorderDim, MechaChamferShape(4.dp))
                        .clickable { activeSlot = slot }
                        .padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(16.dp)
                            .clip(CircleShape)
                            .background(MechaPalettes.parseHexColorOr(hex, Color.Black))
                            .border(1.dp, Color.White, CircleShape)
                    )
                    Text(slot.shortLabel, color = palette.textPrimary, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
            }
        }

        // 16 色精选色板
        MechaCard(title = "选择 ${activeSlot.label}（${draft.hexOf(activeSlot)}）", palette = palette) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                PaletteSwatchHexes.forEach { hex ->
                    val isSel = draft.hexOf(activeSlot).equals(hex, ignoreCase = true)
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(MechaChamferShape(4.dp))
                            .background(MechaSurfaces.Well)
                            .border(if (isSel) 2.dp else 1.dp, if (isSel) palette.accent else MechaSurfaces.BorderDim, MechaChamferShape(4.dp))
                            .clickable { draft = draft.withHex(activeSlot, hex) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(22.dp)
                                .clip(CircleShape)
                                .background(MechaPalettes.parseHexColorOr(hex, Color.Black))
                        )
                    }
                }
            }
        }

        // Mode 4 自定义图案与速度
        if (mode == 4) {
            MechaCard(title = "Mode 4 自定义动画参数", palette = palette) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("常亮", "呼吸", "流水", "彩虹").forEachIndexed { idx, label ->
                        MechaSmallChip(label, pat == idx, palette.accent, palette.onAccent) {
                            pat = idx
                            onLightChange(4, lightBright, draft.primary, idx, spd)
                        }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("速度 $spd", color = palette.textPrimary, fontSize = 11.sp, fontFamily = FontFamily.Monospace, modifier = Modifier.width(56.dp))
                    Slider(
                        value = spd.toFloat(),
                        onValueChange = { spd = it.roundToInt() },
                        onValueChangeFinished = { onLightChange(4, lightBright, draft.primary, pat, spd) },
                        valueRange = 1f..10f,
                        modifier = Modifier.weight(1f),
                        colors = SliderDefaults.colors(thumbColor = palette.accent, activeTrackColor = palette.accent),
                    )
                }
            }
        }

        // 预览 (RAM) / 保存 (NVS) / 恢复出厂
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            MechaActionButton("预览(RAM)", MechaSurfaces.Elevated, palette.accent, Modifier.weight(1f)) {
                onModePalette(mode, draft.bg, draft.primary, draft.secondary, false, false)
            }
            MechaActionButton("保存(NVS)", palette.accent, palette.onAccent, Modifier.weight(1f)) {
                onModePalette(mode, draft.bg, draft.primary, draft.secondary, false, true)
            }
            MechaActionButton("恢复默认", MechaSurfaces.Panel, MechaSafetyColors.Warn, Modifier.weight(1f)) {
                draft = factoryDraft(mode)
                onModePalette(mode, null, null, null, true, true)
            }
        }
    }
}

// ============================================================================
// Tab 1: 独立 4×18 尾灯灯语（全宽零横滚 + 手指拖拽涂抹 + 18 列发送扫光波）
// ============================================================================

@Composable
private fun MatrixWorkbenchTab(
    palette: CockpitPalette,
    matrixRows: List<String>,
    matrixColorHex: String,
    matrixEnabled: Boolean,
    paintMode: Int,
    waveCol: Int,
    onPaintModeChange: (Int) -> Unit,
    onMatrixPreset: (String) -> Unit,
    onMatrixToggleCell: (Int, Int) -> Unit,
    onMatrixApplyCustom: (enable: Boolean, colorHex: String, rows: List<String>) -> Unit,
) {
    var localRows by remember(matrixRows) {
        mutableStateOf(
            List(MatrixPresets.ROWS) { r ->
                matrixRows.getOrElse(r) { "" }.padEnd(MatrixPresets.COLS, '0').take(MatrixPresets.COLS)
            }
        )
    }
    var localColor by remember(matrixColorHex) { mutableStateOf(matrixColorHex) }
    var lastPaintedCell by remember { mutableStateOf<Pair<Int, Int>?>(null) }

    fun setCell(r: Int, c: Int, value: Char) {
        if (r !in 0 until MatrixPresets.ROWS || c !in 0 until MatrixPresets.COLS) return
        val cur = localRows[r][c]
        if (cur == value) return
        localRows = localRows.mapIndexed { idx, line ->
            if (idx != r) line else buildString(MatrixPresets.COLS) {
                append(line)
                setCharAt(c, value)
            }
        }
        onMatrixToggleCell(r, c)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // 5 预设
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            MatrixPresets.PRESETS.keys.forEach { presetName ->
                MechaSmallChip(presetName, false, palette.accent, palette.onAccent) {
                    onMatrixPreset(presetName)
                }
            }
        }

        // 画笔 / 橡皮 / 清空 + 颜色点
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            MechaSmallChip("画笔", paintMode == 1, palette.accent, palette.onAccent) { onPaintModeChange(1) }
            MechaSmallChip("橡皮", paintMode == 0, MechaSafetyColors.Warn, Color(0xFF060709)) { onPaintModeChange(0) }
            MechaSmallChip("清空", false, MechaSafetyColors.Danger, Color.White) {
                localRows = MatrixPresets.EMPTY
            }
            Spacer(modifier = Modifier.weight(1f))
            listOf("#FFD600", "#FF2A4B", "#00E5FF", "#C6FF00", "#FFFFFF").forEach { hex ->
                val sel = localColor.equals(hex, ignoreCase = true)
                Box(
                    modifier = Modifier
                        .size(26.dp)
                        .clip(CircleShape)
                        .background(MechaPalettes.parseHexColorOr(hex, Color.Yellow))
                        .border(if (sel) 2.5.dp else 1.dp, if (sel) Color.White else MechaSurfaces.BorderMid, CircleShape)
                        .clickable { localColor = hex }
                )
            }
        }

        // 全宽 4×18 零横滚交互点阵画板（带 systemGestureExclusion 防止触发系统返回）
        val pixelColor = MechaPalettes.parseHexColorOr(localColor, Color(0xFFFFD600))
        MechaCard(title = "4×18 TAIL MATRIX // 独立尾灯灯语（零横滚拖拽涂抹）", palette = palette, primaryHeader = true) {
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(124.dp)
                    .systemGestureExclusion()
                    .clip(RoundedCornerShape(4.dp))
                    .background(MechaSurfaces.Well)
                    .pointerInput(paintMode) {
                        detectTapGestures { pos ->
                            val c = ((pos.x / size.width) * MatrixPresets.COLS).toInt().coerceIn(0, MatrixPresets.COLS - 1)
                            val r = ((pos.y / size.height) * MatrixPresets.ROWS).toInt().coerceIn(0, MatrixPresets.ROWS - 1)
                            val nextChar = if (localRows[r][c] == '1') '0' else '1'
                            setCell(r, c, nextChar)
                        }
                    }
                    .pointerInput(paintMode) {
                        detectDragGestures(
                            onDragEnd = { lastPaintedCell = null },
                            onDragCancel = { lastPaintedCell = null },
                            onDrag = { change, _ ->
                                change.consume()
                                val pos = change.position
                                val c = ((pos.x / size.width) * MatrixPresets.COLS).toInt().coerceIn(0, MatrixPresets.COLS - 1)
                                val r = ((pos.y / size.height) * MatrixPresets.ROWS).toInt().coerceIn(0, MatrixPresets.ROWS - 1)
                                val key = r to c
                                if (lastPaintedCell != key) {
                                    lastPaintedCell = key
                                    setCell(r, c, if (paintMode == 1) '1' else '0')
                                }
                            }
                        )
                    }
            ) {
                val cellW = size.width / MatrixPresets.COLS
                val cellH = size.height / MatrixPresets.ROWS
                for (r in 0 until MatrixPresets.ROWS) {
                    for (c in 0 until MatrixPresets.COLS) {
                        val lit = localRows[r][c] == '1'
                        val isWave = (c == waveCol)
                        val fill = when {
                            isWave -> MechaSafetyColors.Ok
                            lit -> pixelColor
                            else -> Color(0xFF1A202A)
                        }
                        drawRect(
                            color = fill,
                            topLeft = Offset(c * cellW + 2f, r * cellH + 2f),
                            size = Size((cellW - 4f).coerceAtLeast(2f), (cellH - 4f).coerceAtLeast(2f)),
                        )
                    }
                }
            }
        }

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MechaActionButton("下发手绘灯语", palette.accent, palette.onAccent, Modifier.weight(1f)) {
                onMatrixApplyCustom(true, localColor, localRows)
            }
            MechaActionButton(
                label = if (matrixEnabled) "关闭灯语" else "灯语已关",
                bg = MechaSurfaces.Elevated,
                fg = MechaSafetyColors.Warn,
                modifier = Modifier.weight(1f),
            ) {
                onMatrixApplyCustom(false, localColor, localRows)
            }
        }
    }
}

// ============================================================================
// Tab 2: 外设调校与蜂鸣器/MIDI/NVS 歌单
// ============================================================================

@Composable
private fun PeripheralsAudioWorkbenchTab(
    palette: CockpitPalette,
    telemetry: TelemetryState,
    fanDuty: Int,
    tsmGain: Int,
    torqueFrontPct: Int,
    buzzerDraftText: String,
    onBuzzerDraftChange: (String) -> Unit,
    songNameDraft: String,
    onSongNameChange: (String) -> Unit,
    selectedSongSlot: Int,
    onSelectSongSlot: (Int) -> Unit,
    buzzerImport: BuzzerImportState,
    buzzerStream: BuzzerStreamState,
    songList: SongListState,
    onFanChange: (Int) -> Unit,
    onTsmChange: (Int) -> Unit,
    onTorqueChange: (Int) -> Unit,
    onHornShort: () -> Unit,
    onHornLong: () -> Unit,
    onHornWarn: () -> Unit,
    onPlaySong: () -> Unit,
    onPlayBuzzerSeq: (List<Pair<Int, Int>>) -> Unit,
    onImportMidi: () -> Unit,
    onPickMidiTrack: (Int) -> Unit,
    onPreviewBuzzer: (List<BuzzerNote>) -> Unit,
    onStopBuzzerPreview: () -> Unit,
    onSendBuzzerStream: (List<BuzzerNote>) -> Unit,
    onSendBuzzerAbort: () -> Unit,
    onSongSave: (Int, String, List<BuzzerNote>) -> Unit,
    onSongPlay: (Int) -> Unit,
    onSongDelete: (Int) -> Unit,
    onSongRefresh: () -> Unit,
) {
    var fanSlider by remember(fanDuty) { mutableFloatStateOf(fanDuty.toFloat()) }
    var tsmSlider by remember(tsmGain) { mutableFloatStateOf(tsmGain.toFloat()) }
    var torqueSlider by remember(torqueFrontPct) { mutableFloatStateOf(torqueFrontPct.toFloat()) }

    var feedbackText by remember { mutableStateOf<String?>(null) }
    var isFeedbackError by remember { mutableStateOf(false) }
    var pendingSongTotal by remember { mutableIntStateOf(0) }

    fun parseText(src: String): List<BuzzerNote>? {
        return try {
            val notes = BuzzerTextParser.parse(src)
            isFeedbackError = false
            feedbackText = "共 ${notes.size} 音（车端单首上限 ${CarNetworkClient.MAX_SONG_NOTES} 音）"
            notes
        } catch (e: Exception) {
            isFeedbackError = true
            feedbackText = e.message ?: "曲谱解析失败"
            null
        }
    }

    LaunchedEffect(songList.revision) {
        if (songList.revision > 0L && !songList.status.isNullOrBlank()) {
            val st = songList.status
            isFeedbackError = st.contains("失败") || st.contains("错") || st.contains("err", ignoreCase = true)
            feedbackText = if (pendingSongTotal > CarNetworkClient.MAX_SONG_NOTES && !isFeedbackError) {
                "$st（原导入 $pendingSongTotal 音，车端只存前 ${CarNetworkClient.MAX_SONG_NOTES} 音）"
            } else {
                st
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // 车辆调校卡
        MechaCard(title = "VEHICLE TUNING // 底盘与散热调校", palette = palette, primaryHeader = true) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("风扇 ${fanSlider.roundToInt()}%", color = palette.textPrimary, fontSize = 11.sp, fontFamily = FontFamily.Monospace, modifier = Modifier.width(72.dp))
                Slider(
                    value = fanSlider,
                    onValueChange = { fanSlider = it },
                    onValueChangeFinished = { onFanChange(fanSlider.roundToInt()) },
                    valueRange = 0f..100f,
                    modifier = Modifier.weight(1f),
                    colors = SliderDefaults.colors(thumbColor = palette.accent, activeTrackColor = palette.accent),
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = if (telemetry.imuOk) "TSM ${tsmSlider.roundToInt()}%" else "TSM (无IMU)",
                    color = if (telemetry.imuOk) palette.textPrimary else MechaSurfaces.TextMuted,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier.width(86.dp),
                )
                Slider(
                    value = tsmSlider,
                    onValueChange = { tsmSlider = it },
                    onValueChangeFinished = { onTsmChange(tsmSlider.roundToInt()) },
                    enabled = telemetry.imuOk,
                    valueRange = 0f..100f,
                    modifier = Modifier.weight(1f),
                    colors = SliderDefaults.colors(thumbColor = palette.accent, activeTrackColor = palette.accent),
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("扭矩 F${torqueSlider.roundToInt()}", color = palette.textPrimary, fontSize = 11.sp, fontFamily = FontFamily.Monospace, modifier = Modifier.width(72.dp))
                listOf(50 to "50:50", 30 to "30:70", 0 to "0:100").forEach { (pct, lbl) ->
                    MechaSmallChip(lbl, torqueSlider.roundToInt() == pct, palette.accent, palette.onAccent) {
                        torqueSlider = pct.toFloat()
                        onTorqueChange(pct)
                    }
                }
            }
            Slider(
                value = torqueSlider,
                onValueChange = { torqueSlider = it },
                onValueChangeFinished = { onTorqueChange(torqueSlider.roundToInt()) },
                valueRange = 0f..100f,
                colors = SliderDefaults.colors(thumbColor = palette.accent, activeTrackColor = palette.accent),
            )
        }

        // 喇叭与曲谱流式下发
        MechaCard(title = "蜂鸣器与曲谱 / MIDI 导入", palette = palette) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                MechaSmallChip("短鸣", false, palette.accent, palette.onAccent, onHornShort)
                MechaSmallChip("长鸣", false, palette.accent, palette.onAccent, onHornLong)
                MechaSmallChip("警示音", false, MechaSafetyColors.Warn, Color(0xFF060709), onHornWarn)
                MechaSmallChip("《春日影》", false, palette.accent, palette.onAccent, onPlaySong)
                MechaSmallChip("导入 MIDI", false, palette.accent, palette.onAccent, onImportMidi)
            }

            if (buzzerImport.tracks.isNotEmpty()) {
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    buzzerImport.tracks.forEach { (idx, name) ->
                        MechaSmallChip("轨$idx:$name", false, palette.accent, palette.onAccent) { onPickMidiTrack(idx) }
                    }
                }
            }

            OutlinedTextField(
                value = buzzerDraftText,
                onValueChange = onBuzzerDraftChange,
                label = { Text("简谱 / 频率:毫秒 / JSON", fontSize = 10.sp) },
                modifier = Modifier.fillMaxWidth(),
                maxLines = 3,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = palette.textPrimary,
                    unfocusedTextColor = palette.textPrimary,
                    focusedBorderColor = palette.accent,
                    unfocusedBorderColor = MechaSurfaces.BorderMid,
                ),
            )

            feedbackText?.let { msg ->
                Text(
                    text = msg,
                    color = if (isFeedbackError) MechaSafetyColors.Danger else MechaSafetyColors.Ok,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                )
            }

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                MechaActionButton("试听", MechaSurfaces.Elevated, palette.textPrimary, Modifier.weight(1f)) {
                    parseText(buzzerDraftText)?.let(onPreviewBuzzer)
                }
                MechaActionButton("停试听", MechaSurfaces.Panel, MechaSurfaces.TextSub, Modifier.weight(1f), onStopBuzzerPreview)
                MechaActionButton("下发到车", palette.accent, palette.onAccent, Modifier.weight(1f)) {
                    parseText(buzzerDraftText)?.let { notes ->
                        if (notes.size <= 32) {
                            onPlayBuzzerSeq(notes.map { it.freqHz to it.durationMs })
                        } else {
                            onSendBuzzerStream(notes)
                        }
                    }
                }
                if (buzzerStream.active) {
                    MechaActionButton("中止", MechaSafetyColors.Danger, Color.White, Modifier.weight(1f), onSendBuzzerAbort)
                }
            }

            if (buzzerStream.active) {
                Text(
                    text = "流式播放中：已播 ${buzzerStream.played} / 已推 ${buzzerStream.off} · credit=${buzzerStream.credit}",
                    color = palette.accent,
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace,
                )
            }
        }

        // 车端歌单（NVS 1..6 槽位）
        MechaCard(title = "车端歌单（NVS 槽位 1..6）", palette = palette) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                (1..6).forEach { slot ->
                    MechaSmallChip("#$slot", selectedSongSlot == slot, palette.accent, palette.onAccent) {
                        onSelectSongSlot(slot)
                    }
                }
                Spacer(modifier = Modifier.weight(1f))
                MechaSmallChip("刷新", false, palette.accent, palette.onAccent, onSongRefresh)
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = songNameDraft,
                    onValueChange = onSongNameChange,
                    label = { Text("曲名", fontSize = 10.sp) },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = palette.textPrimary,
                        unfocusedTextColor = palette.textPrimary,
                        focusedBorderColor = palette.accent,
                        unfocusedBorderColor = MechaSurfaces.BorderMid,
                    ),
                )
                MechaActionButton("存槽#$selectedSongSlot", palette.accent, palette.onAccent, Modifier.width(86.dp)) {
                    parseText(buzzerDraftText)?.let { notes ->
                        pendingSongTotal = notes.size
                        onSongSave(selectedSongSlot, songNameDraft.ifBlank { "曲目$selectedSongSlot" }, notes)
                    }
                }
            }
            songList.songs.forEach { slot ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(MechaChamferShape(4.dp))
                        .background(MechaSurfaces.Well)
                        .padding(horizontal = 8.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("#${slot.id} (${slot.count}音)", color = palette.textPrimary, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        MechaSmallChip("播放", false, MechaSafetyColors.Ok, Color(0xFF060709)) { onSongPlay(slot.id) }
                        MechaSmallChip("删除", false, MechaSafetyColors.Danger, Color.White) { onSongDelete(slot.id) }
                    }
                }
            }
        }
    }
}

// ============================================================================
// Tab 3: 诊断、5 套机甲主题、fxLite、OTA（5s 二次确认）与安全事件黑匣子
// ============================================================================

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DiagnosticsOtaWorkbenchTab(
    palette: CockpitPalette,
    telemetry: TelemetryState,
    mechaThemeId: String,
    onSelectMechaTheme: (String) -> Unit,
    fxLite: Boolean,
    onToggleFxLite: (Boolean) -> Unit,
    safetyEvents: List<SafetyEventEntry>,
    otaStatusText: String,
    otaProgressPct: Int,
    appUpdateStatusText: String,
    appUpdateProgressPct: Int,
    latestManifest: UpdateManifest?,
    cachedFirmware: CachedFirmwareMeta?,
    useUpdateMirror: Boolean,
    manifestUrl: String,
    onManifestUrlChange: (String) -> Unit,
    onToggleUpdateMirror: (Boolean) -> Unit,
    onGyroCal: () -> Unit,
    onUpdateCredentials: (newPin: String, newApPass: String) -> Unit,
    onSelectFirmwareBin: () -> Unit,
    onSelectFirmwareMeta: () -> Unit,
    onStartFirmwareOta: () -> Unit,
    onCheckAppUpdate: () -> Unit,
    onInstallAppUpdate: () -> Unit,
    onCacheFirmware: () -> Unit,
    onStartCachedFirmwareOta: () -> Unit,
    onOpenNetworkSettings: () -> Unit,
    onUseCachedFirmware: () -> Unit,
) {
    var newPin by remember { mutableStateOf("") }
    var newApPass by remember { mutableStateOf("") }
    var credConfirmArmed by remember { mutableStateOf(false) }
    var cachedOtaConfirm by remember { mutableStateOf(false) }
    var localOtaConfirm by remember { mutableStateOf(false) }

    LaunchedEffect(credConfirmArmed) {
        if (credConfirmArmed) {
            delay(3000)
            credConfirmArmed = false
        }
    }
    LaunchedEffect(cachedOtaConfirm) {
        if (cachedOtaConfirm) {
            delay(5000)
            cachedOtaConfirm = false
        }
    }
    LaunchedEffect(localOtaConfirm) {
        if (localOtaConfirm) {
            delay(5000)
            localOtaConfirm = false
        }
    }

    val faults = remember(telemetry.faultMask) { CarProtocolConfig.decodeFaults(telemetry.faultMask) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // 1. 新东京机甲 5 套主题 + 特效性能分级
        MechaCard(title = "UI THEME PALETTE // 机甲配色切换（安全色锁定）", palette = palette, primaryHeader = true) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                MechaPalettes.presets.forEach { preset ->
                    MechaSmallChip(
                        label = preset.displayName,
                        selected = mechaThemeId == preset.id,
                        accent = preset.accent,
                        onAccent = preset.onAccent,
                        onClick = { onSelectMechaTheme(preset.id) },
                    )
                }
                MechaSmallChip(
                    label = "05 车灯联动",
                    selected = mechaThemeId == "sync",
                    accent = palette.accent,
                    onAccent = palette.onAccent,
                    onClick = { onSelectMechaTheme("sync") },
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("省电精简特效（fxLite）", color = palette.textPrimary, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    Text("关闭雷达扫光、速度流光与火花粒子，强光户外更清晰", color = MechaSurfaces.TextMuted, fontSize = 9.sp)
                }
                Switch(
                    checked = fxLite,
                    onCheckedChange = onToggleFxLite,
                    colors = SwitchDefaults.colors(checkedThumbColor = palette.onAccent, checkedTrackColor = palette.accent),
                )
            }
        }

        // 2. 硬件传感器与故障诊断
        MechaCard(title = "硬件诊断 // FAULT MASK 0x${telemetry.faultMask.toString(16).uppercase()}", palette = palette) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SensorChip("IMU", telemetry.imuOk)
                SensorChip("INA226", telemetry.inaOk)
                SensorChip("TEMP 25℃(无传感)", telemetry.tempOk)
            }
            if (faults.isEmpty()) {
                Text("当前无活跃故障", color = MechaSafetyColors.Ok, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
            } else {
                faults.forEach { f ->
                    Text("• $f", color = MechaSafetyColors.Danger, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                }
            }
            telemetry.lastAckCmd?.let {
                Text("最后应答：$it", color = MechaSurfaces.TextSub, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
            }
            telemetry.lastCmdError?.let {
                Text("命令报错：$it", color = MechaSafetyColors.Warn, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                MechaActionButton("IMU 零偏校准", MechaSurfaces.Elevated, palette.accent, Modifier.weight(1f), onGyroCal)
                MechaActionButton("系统 WiFi 切网", MechaSurfaces.Elevated, palette.textPrimary, Modifier.weight(1f), onOpenNetworkSettings)
            }
        }

        // 3. 安全事件黑匣子（最近 10 条）
        MechaCard(title = "安全事件黑匣子（最近 10 条）", palette = palette) {
            if (safetyEvents.isEmpty()) {
                Text("暂无安全事件记录", color = MechaSurfaces.TextMuted, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
            } else {
                safetyEvents.take(10).forEach { ev ->
                    val c = when (ev.severity) {
                        SafetyEventSeverity.DANGER -> MechaSafetyColors.Danger
                        SafetyEventSeverity.WARN -> MechaSafetyColors.Warn
                        SafetyEventSeverity.OK -> MechaSafetyColors.Ok
                        SafetyEventSeverity.INFO -> MechaSurfaces.TextSub
                    }
                    Text(
                        text = "[${ev.timestampLabel}] ${ev.tag} · ${ev.message}",
                        color = c,
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 2,
                    )
                }
            }
        }

        // 4. 修改配对 PIN 与 AP 密码（两步确认）
        MechaCard(title = "配对凭据维护（仅锁车/故障态可用）", palette = palette) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(
                    value = newPin,
                    onValueChange = { newPin = it },
                    label = { Text("新 PIN (≥6位)", fontSize = 10.sp) },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                    colors = OutlinedTextFieldDefaults.colors(focusedTextColor = palette.textPrimary, unfocusedTextColor = palette.textPrimary),
                )
                OutlinedTextField(
                    value = newApPass,
                    onValueChange = { newApPass = it },
                    label = { Text("新 AP 密码 (≥8位)", fontSize = 10.sp) },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                    colors = OutlinedTextFieldDefaults.colors(focusedTextColor = palette.textPrimary, unfocusedTextColor = palette.textPrimary),
                )
            }
            val validCred = newPin.length >= 6 && newApPass.length >= 8
            MechaActionButton(
                label = if (credConfirmArmed) "3s 内再次点击确认修改" else "修改 PIN 与 AP 密码",
                bg = if (credConfirmArmed) MechaSafetyColors.Warn else MechaSurfaces.Elevated,
                fg = if (credConfirmArmed) Color(0xFF060709) else if (validCred) palette.accent else MechaSurfaces.TextMuted,
                modifier = Modifier.fillMaxWidth(),
            ) {
                if (!validCred) return@MechaActionButton
                if (credConfirmArmed) {
                    credConfirmArmed = false
                    onUpdateCredentials(newPin, newApPass)
                    newPin = ""
                    newApPass = ""
                } else {
                    credConfirmArmed = true
                }
            }
        }

        // 5. 版本展示与双通道 OTA（5s 二次确认）
        MechaCard(
            title = "App v${CarProtocolConfig.APP_VERSION_NAME} · FW ${telemetry.fw} (code ${telemetry.fwCode}, minVer ${telemetry.minVer})",
            palette = palette,
        ) {
            Text(appUpdateStatusText, color = MechaSurfaces.TextSub, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
            if (appUpdateProgressPct in 1..99) {
                Text("下载进度 $appUpdateProgressPct%", color = palette.accent, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                MechaActionButton("检查更新", MechaSurfaces.Elevated, palette.accent, Modifier.weight(1f), onCheckAppUpdate)
                MechaActionButton("镜像:${if (useUpdateMirror) "开" else "关"}", MechaSurfaces.Panel, palette.textPrimary, Modifier.weight(1f)) {
                    onToggleUpdateMirror(!useUpdateMirror)
                }
                if (latestManifest != null) {
                    MechaActionButton("安装APK", palette.accent, palette.onAccent, Modifier.weight(1f), onInstallAppUpdate)
                    MechaActionButton("缓存固件", MechaSurfaces.Elevated, MechaSafetyColors.Ok, Modifier.weight(1f), onCacheFirmware)
                }
            }

            if (cachedFirmware != null) {
                Text(
                    text = "已缓存固件：${cachedFirmware.fwVersion} (code ${cachedFirmware.fwVersionCode})",
                    color = MechaSafetyColors.Ok,
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace,
                )
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    MechaActionButton("使用缓存", MechaSurfaces.Elevated, palette.textPrimary, Modifier.weight(1f), onUseCachedFirmware)
                    MechaActionButton(
                        label = if (cachedOtaConfirm) "5s内再点确认刷写" else "刷写缓存固件",
                        bg = if (cachedOtaConfirm) MechaSafetyColors.Danger else MechaSurfaces.Elevated,
                        fg = if (cachedOtaConfirm) Color.White else MechaSafetyColors.Warn,
                        modifier = Modifier.weight(1f),
                    ) {
                        if (cachedOtaConfirm) {
                            cachedOtaConfirm = false
                            onStartCachedFirmwareOta()
                        } else {
                            cachedOtaConfirm = true
                        }
                    }
                }
            }

            Text(otaStatusText, color = MechaSurfaces.TextSub, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
            if (otaProgressPct in 1..99) {
                Text("OTA 刷写进度 $otaProgressPct%", color = MechaSafetyColors.Warn, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                MechaActionButton("选 .bin", MechaSurfaces.Panel, palette.textPrimary, Modifier.weight(1f), onSelectFirmwareBin)
                MechaActionButton("选 .json", MechaSurfaces.Panel, palette.textPrimary, Modifier.weight(1f), onSelectFirmwareMeta)
                MechaActionButton(
                    label = if (localOtaConfirm) "5s确认刷入" else "离线刷写",
                    bg = if (localOtaConfirm) MechaSafetyColors.Danger else MechaSurfaces.Elevated,
                    fg = if (localOtaConfirm) Color.White else MechaSafetyColors.Warn,
                    modifier = Modifier.weight(1f),
                ) {
                    if (localOtaConfirm) {
                        localOtaConfirm = false
                        onStartFirmwareOta()
                    } else {
                        localOtaConfirm = true
                    }
                }
            }
        }
    }
}

// ============================================================================
// 通用机甲卡片 / 按钮 / 芯片组件
// ============================================================================

@Composable
private fun MechaCard(
    title: String,
    palette: CockpitPalette,
    primaryHeader: Boolean = false,
    content: @Composable () -> Unit,
) {
    val shape = MechaChamferShape(6.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(Color(0xF2121721))
            .border(1.dp, Color(0x18FFFFFF), shape)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(if (primaryHeader) palette.accent else MechaSurfaces.Elevated)
        ) {
            if (primaryHeader) {
                Canvas(modifier = Modifier.matchParentSize()) {
                    val startX = size.width - 48f * density
                    var x = startX
                    while (x < size.width + size.height) {
                        drawLine(Color(0x2E000000), Offset(x, 0f), Offset(x - size.height, size.height), 4f)
                        x += 10f
                    }
                }
            }
            Text(
                text = title,
                color = if (primaryHeader) palette.onAccent else palette.accent,
                fontSize = 10.5.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Black,
                letterSpacing = 0.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            )
        }
        Column(
            modifier = Modifier.fillMaxWidth().padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            content()
        }
    }
}

@Composable
private fun MechaSmallChip(
    label: String,
    selected: Boolean,
    accent: Color,
    onAccent: Color,
    onClick: () -> Unit,
) {
    val shape = MechaChamferShape(4.dp)
    Box(
        modifier = Modifier
            .heightIn(min = 34.dp)
            .clip(shape)
            .background(if (selected) accent else MechaSurfaces.Panel)
            .border(1.dp, if (selected) accent else MechaSurfaces.BorderMid, shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = if (selected) onAccent else MechaSurfaces.TextMain,
            fontSize = 10.sp,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
        )
    }
}

@Composable
private fun MechaActionButton(
    label: String,
    bg: Color,
    fg: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val shape = MechaChamferShape(5.dp)
    Box(
        modifier = modifier
            .heightIn(min = 40.dp)
            .clip(shape)
            .background(bg)
            .border(1.dp, MechaSurfaces.BorderMid, shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = fg,
            fontSize = 11.sp,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
        )
    }
}

@Composable
private fun SensorChip(label: String, ok: Boolean) {
    val col = if (ok) MechaSafetyColors.Ok else MechaSafetyColors.Danger
    Box(
        modifier = Modifier
            .clip(MechaChamferShape(4.dp))
            .background(col.copy(alpha = 0.14f))
            .border(1.dp, col, MechaChamferShape(4.dp))
            .padding(horizontal = 8.dp, vertical = 4.dp),
    ) {
        Text(
            text = "$label ${if (ok) "OK" else "OFF"}",
            color = col,
            fontSize = 10.sp,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold,
        )
    }
}
