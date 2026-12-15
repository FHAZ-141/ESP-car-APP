@file:OptIn(ExperimentalLayoutApi::class)

package com.esp32s3.car.ui


import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt
import com.esp32s3.car.audio.BuzzerNote
import com.esp32s3.car.audio.BuzzerTextParser
import com.esp32s3.car.protocol.AppUpdateManager
import com.esp32s3.car.protocol.BuzzerImportState
import com.esp32s3.car.protocol.SongListState
import com.esp32s3.car.protocol.BuzzerStreamState
import com.esp32s3.car.protocol.CarNetworkClient
import com.esp32s3.car.protocol.CachedFirmwareMeta
import com.esp32s3.car.protocol.CarProtocolConfig
import com.esp32s3.car.protocol.DriveModePreset
import com.esp32s3.car.protocol.MatrixPresets
import com.esp32s3.car.protocol.SafetyState
import com.esp32s3.car.protocol.TelemetryState
import com.esp32s3.car.protocol.UpdateManifest

/**
 * 右侧三页抽屉（独立拆分，便于后续 Agent 单独迭代灯效/外设/维护页）：
 * Tab 0: 灯效 / 三区点阵预览 (L0-L7) / 4×18 尾灯像素灯语（预设 + 手绘）
 * Tab 1: 外设 / 调校（喇叭、春日影与自定义音乐 buzzer_seq、风扇、TSM、扭矩分配、无头回正、旋转中心）
 * Tab 2: 维护 / OTA（9 位故障诊断、IMU 校准、修改 PIN/AP 密码、小车 OTA、App 自身更新）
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
    /** v2.3.2-rc7：每灯效三色 */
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
    /** v2.3.1 歌曲导入：MIDI 解析状态（由 MainActivity 持有） */
    buzzerImport: BuzzerImportState = BuzzerImportState(),
    /** v2.3.1 流式下发回执（credit/played），面板据此显示进度 */
    buzzerStream: BuzzerStreamState = BuzzerStreamState(),
    onImportMidi: () -> Unit = {},
    onPickMidiTrack: (Int) -> Unit = {},
    onPreviewBuzzer: (List<BuzzerNote>) -> Unit = {},
    onStopBuzzerPreview: () -> Unit = {},
    onSendBuzzerStream: (List<BuzzerNote>) -> Unit = {},
    onSendBuzzerAbort: () -> Unit = {},
    /** v2.3.1 车端 NVS 歌单状态（1..6 槽位） */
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
    // ---- D3.3 11 状态预览输入：由根屏传入真实本机状态（默认值兼容其它调用点）----
    turnMode: Int = 0,
    touchBrake: Boolean = false,
    touchHandbrake: Boolean = false,
    estopActive: Boolean = false
) {
    // [P1-8] 表头固定、内容自滚。
    // T-003 第 2 批：三顶 tab 换成「左侧 120dp 段轴 + 右侧单卡片」。
    // 段轴四段：light=灯效/配色、matrix=尾灯灯语、tune=外设/调校、check=诊断/OTA。
    // activeTab 对外仍是 0/1/2，light|matrix 共用 0，不逼改 CockpitRootScreen。
    var segment by remember {
        mutableIntStateOf(
            when (activeTab) {
                1 -> 2
                2 -> 3
                else -> 0
            }
        )
    }
    // 外部 activeTab 变化（如「故障明细」直接打开维护页）→ 段轴跟随；
    // light/matrix 之间切换时 activeTab 仍是 0，不会把用户拽回第一段。
    LaunchedEffect(activeTab) {
        val target = when (activeTab) {
            0 -> if (segment == 1) 1 else 0
            1 -> 2
            else -> 3
        }
        if (target != segment) segment = target
    }
    val segmentLabels = listOf(
        "灯怎么亮更好看" to "灯效 / 配色",
        "尾灯想说什么" to "4×18 灯语",
        "这台车怎么调" to "外设 / 调校",
        "给它检查一下" to "诊断 / OTA"
    )
    val contentScroll = rememberScrollState()
    val drawerScope = rememberCoroutineScope()
    LaunchedEffect(segment) { contentScroll.scrollTo(0) }

    Column(
        modifier = modifier
            .background(palette.panelBgElevated)
            .border(
                CockpitTokens.strokeEmphasis,
                // [B-021] 抽屉是浮层，描边要比普通面板亮一档，否则暗底上看不出"浮在上面"
                palette.panelEdgeFloating,
                RoundedCornerShape(palette.cornerRadius)
            )
            .padding(horizontal = 4.dp, vertical = 6.dp)
            // 抽屉自身吃掉点击：外壳内距、标题行留白、段轴下方空白都不能穿到遮罩上，
            // 否则点这些「看着是抽屉」的地方会把抽屉关掉。
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null
            ) {}
            .semantics { paneTitle = "外设抽屉" }
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    segmentLabels[segment].first,
                    color = palette.textPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Text("外设抽屉", color = palette.textMuted, fontSize = 10.sp)
            }
            // 关闭键保持 48dp 命中区
            Box(
                modifier = Modifier
                    .size(MinTouchTarget)
                    .clip(RoundedCornerShape(palette.cornerRadius))
                    .clickable(role = Role.Button, onClick = onClose)
                    .semantics { contentDescription = "关闭外设抽屉" },
                contentAlignment = Alignment.Center
            ) {
                Text("×", color = palette.textMuted, fontSize = 20.sp)
            }
        }

        Spacer(Modifier.height(6.dp))

        Row(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            DrawerSegmentRail(
                labels = segmentLabels,
                selectedIndex = segment,
                palette = palette
            ) { idx ->
                segment = idx
                onTabSelect(
                    when (idx) {
                        0, 1 -> 0
                        2 -> 1
                        else -> 2
                    }
                )
            }
            // 右侧单卡片：卡片自己滚动，段轴不动
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(palette.cornerRadius))
                    .background(palette.panelBg)
                    .border(
                        CockpitTokens.hairline,
                        palette.panelBorder,
                        RoundedCornerShape(palette.cornerRadius)
                    )
                    // 卡片自身消费点击：否则点卡片留白会穿透到下层遮罩，把抽屉误关
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) { }
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(contentScroll)
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
        when (activeTab) {
            0 -> LightingDrawerTab(
                palette = palette,
                simLayer = simLayer,
                lightMode = lightMode,
                lightBright = lightBright,
                customColorHex = customColorHex,
                customPattern = customPattern,
                customSpeed = customSpeed,
                matrixRows = matrixRows,
                matrixColorHex = matrixColorHex,
                matrixEnabled = matrixEnabled,
                safetyState = telemetry.safetyState,
                onSimLayerSelect = onSimLayerSelect,
                onLightChange = onLightChange,
                onApplyRecommendedLighting = onApplyRecommendedLighting,
                onSaveLightingAsDefault = onSaveLightingAsDefault,
                modeLightBinds = modeLightBinds,
                onBindModeLight = onBindModeLight,
                onEnterDetail = { drawerScope.launch { contentScroll.scrollTo(0) } },
                modePalettes = modePalettes,
                onModePalette = onModePalette,
                // D3.3 11 状态预览：以下值均取自本调用点作用域已有的 telemetry / 参数。
                vbat = telemetry.vbat,
                yawRate = telemetry.yawRateDps,
                slipAngle = telemetry.slipEstDeg,
                // 轮速均值由作用域已有的 telemetry.wheelRpm 推导（不是伪造值）
                avgWheelRpm = telemetry.wheelRpm.average().toFloat(),
                // armed 由作用域已有的 telemetry.safetyState == ARMED 推导（不是伪造值）
                armed = telemetry.safetyState == SafetyState.ARMED,
                // D3.3 11 状态预览：本机转向/脚刹/手刹/急停由根屏透传
                turnMode = turnMode,
                touchBrake = touchBrake,
                touchHandbrake = touchHandbrake,
                estopActive = estopActive,
                onMatrixPreset = onMatrixPreset,
                onMatrixToggleCell = onMatrixToggleCell,
                onMatrixApplyCustom = onMatrixApplyCustom,
                showLighting = segment == 0,
                showMatrix = segment == 1
            )
            1 -> PeripheralsDrawerTab(
                palette = palette,
                telemetry = telemetry,
                pivotCenter = pivotCenter,
                fanDuty = fanDuty,
                tsmGain = tsmGain,
                torqueFrontPct = torqueFrontPct,
                onSelectPivot = onSelectPivot,
                onHornShort = onHornShort,
                onHornLong = onHornLong,
                onHornWarn = onHornWarn,
                onPlaySong = onPlaySong,
                onPlayBuzzerSeq = onPlayBuzzerSeq,
            buzzerImport = buzzerImport,
            buzzerStream = buzzerStream,
            onImportMidi = onImportMidi,
            onPickMidiTrack = onPickMidiTrack,
            onPreviewBuzzer = onPreviewBuzzer,
            onStopBuzzerPreview = onStopBuzzerPreview,
            onSendBuzzerStream = onSendBuzzerStream,
            onSendBuzzerAbort = onSendBuzzerAbort,
            songList = songList,
            onSongSave = onSongSave,
            onSongPlay = onSongPlay,
            onSongDelete = onSongDelete,
            onSongRefresh = onSongRefresh,
                onFanChange = onFanChange,
                onTsmChange = onTsmChange,
                onTorqueChange = onTorqueChange,
                onHeadlessZero = onHeadlessZero
            )
            2 -> MaintenanceDrawerTab(
                palette = palette,
                telemetry = telemetry,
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
                onGyroCal = onGyroCal,
                onUpdateCredentials = onUpdateCredentials,
                onSelectFirmwareBin = onSelectFirmwareBin,
                onSelectFirmwareMeta = onSelectFirmwareMeta,
                onStartFirmwareOta = onStartFirmwareOta,
                onCheckAppUpdate = onCheckAppUpdate,
                onInstallAppUpdate = onInstallAppUpdate,
                onCacheFirmware = onCacheFirmware,
                onStartCachedFirmwareOta = onStartCachedFirmwareOta,
                onOpenNetworkSettings = onOpenNetworkSettings,
                onUseCachedFirmware = onUseCachedFirmware
            )
        }
                }
            }
        }
    }
}

/**
 * 固件内置三色（规格 D2，顺序 = 主 / 辅 / 底）。
 * 为什么只做常量表：协议里没有 per-mode 颜色字段，0–3、5–11 的颜色写死在固件里，
 * App 只能照表展示，下发反而会覆盖车端保存的「4 自定义」颜色（规格 D4「关键注意」）。
 * 模式 0 另有漂移暖色一套（#E8122A / #FF5842 / #6E001A），由固件按驾驶模式选用；
 * 本抽屉的参数列表不能改（没有驾驶模式入参），列表统一展示街车色。
 * 模式 3 的底色按 D2 的「暗部 10%」取主色的 10%。
 */
private val BuiltinModeColors: Map<Int, List<String>> = mapOf(
    0 to listOf("#1E84BE", "#BAECFF", "#000E26"),
    1 to listOf("#00D0E2", "#EC00B2", "#00182C"),
    // 固件是 bg 0x38004A / primary 0xA81200 / secondary 0xFF9618（lighting_engine.cpp:230），本表按 [主,辅,底] 排。
    2 to listOf("#A81200", "#FF9618", "#38004A"),
    3 to listOf("#FF0008", "#001CFF", "#190000"),
    5 to listOf("#00E4FF", "#EB00AF", "#080E22"),
    6 to listOf("#22C8FF", "#9A5CFF", "#000000"),
    7 to listOf("#00DC78", "#FF4600", "#060C12"),
    8 to listOf("#E6A83A", "#FFF2CC", "#120C04"),
    9 to listOf("#00E676", "#B8FFE0", "#021008"),
    10 to listOf("#FF9E00", "#FFF0B3", "#140A00"),
    11 to listOf("#9EFF00", "#00E5FF", "#081018")
)

/**
 * 把 #RRGGBB 按亮度系数缩放，不引第三方依赖。
 * 为什么需要：模式 4 只有一个全局 color 可下发，辅色/底色只能由主色本地推导，
 * 系数 0.60 / 0.08 与固件流水图案 mul1(base, 0.08f) 的暗底观感对齐（规格 D3.1/D4）。
 */
private fun scaleHexBrightness(hex: String, factor: Float): String = runCatching {
    val rgb = hex.removePrefix("#").toLong(16)
    val r = ((rgb shr 16) and 0xFF).toInt()
    val g = ((rgb shr 8) and 0xFF).toInt()
    val b = (rgb and 0xFF).toInt()
    fun scaled(v: Int) = (v * factor).toInt().coerceIn(0, 255)
    "#%02X%02X%02X".format(scaled(r), scaled(g), scaled(b))
}.getOrDefault("#000000")

/** 统一取某个灯效的三色预览：4 自定义由主色推导，其余读固件内置表。 */
private fun modeColorsFor(mode: Int, customColorHex: String): List<String> =
    if (mode == 4) {
        listOf(
            customColorHex,
            scaleHexBrightness(customColorHex, 0.60f),
            scaleHexBrightness(customColorHex, 0.08f)
        )
    } else {
        // 兜底也必须是 modeColorsFor 的返回值约定 [主, 辅, 底]，否则调用方按 [底,主,辅] 取会拿到纯黑
        BuiltinModeColors[mode] ?: listOf("#00D4FF", "#000000", "#000000")
    }

/** 安全覆盖提示：列表页与二级页共用同一段文案，避免两处走偏（规格 D4「LOCKED / FAULT 期间」）。 */
@Composable
private fun LightingSafetyOverrideNotice(safetyState: SafetyState, palette: CockpitPalette) {
    if (safetyState == SafetyState.FAULT_LATCHED || safetyState == SafetyState.LOCKED) {
        val overrideText = if (safetyState == SafetyState.FAULT_LATCHED) {
            "安全覆盖中·设定保留：故障锁存期间车端强制 L7 全红 2Hz 爆闪，以下灯效设定只保存、不生效。"
        } else {
            "安全覆盖中·设定保留：锁车期间车端为 L5b 冷蓝呼吸（亮度硬顶 ≤45），以下设定解锁后生效。"
        }
        Text(
            text = overrideText,
            color = palette.warn,
            fontSize = 11.sp,
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, palette.warn)
                .padding(8.dp)
        )
    }
}

/**
 * 灯效列表行（T-004 竖排整宽行）：左侧编号 + 名称，右侧三色缩略 + 选中态，整行可点。
 *
 * 为什么整宽单列而不是多列 chip：抽屉卡片内容宽只有 168dp（手机 336 − 段轴 120 − 各层内距），
 * 三列 chip 会把「参量像素」「离心光翼」这类四字名压到 0–30dp 再撑高行高（方案 §10.1）。
 * 整宽行让名称永远一行显示完，触摸目标用 [MinTouchTarget]+8 兜住车载颠簸下的误触。
 *
 * 三色顺序固定「主 / 辅 / 底」并标注出来：固件内部是 [bg, primary, secondary]，
 * 列表按人眼先看亮色的习惯倒排，标注就是防止两套顺序被读串。
 */
@Composable
private fun LightingModeRow(
    mode: Int,
    name: String,
    colors: List<String>,
    inUse: Boolean,
    palette: CockpitPalette,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = MinTouchTarget + 8.dp)
            .clip(RoundedCornerShape(palette.cornerRadius))
            .background(if (inUse) palette.accentSoft else palette.chipIdleBg)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        // 编号单独做成小徽标：列表名里已经带了「0 」，这里再抽一次是为了让 0–11 竖排对齐
        Box(
            modifier = Modifier
                .widthIn(min = LightPaletteTokens.badgeWidth)
                .heightIn(min = LightPaletteTokens.badgeWidth)
                .clip(RoundedCornerShape(3.dp))
                .background(if (inUse) palette.accent else palette.panelBorder),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = mode.toString(),
                color = if (inUse) palette.onAccent else palette.textMuted,
                fontSize = 9.sp,
                fontWeight = FontWeight.Bold
            )
        }
        Text(
            text = name,
            color = if (inUse) palette.accent else palette.textPrimary,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        // 三色顺序固定为主 / 辅 / 底；9sp 小字同样按这个顺序标注
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                colors.take(3).forEach { hex ->
                    Box(
                        Modifier
                            .size(14.dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(parseHexColor(hex, palette.accent))
                    )
                }
            }
            Text("主 辅 底", color = palette.textMuted, fontSize = 9.sp)
        }
        if (inUse) {
            Text("使用中", color = palette.accent, fontSize = 9.sp, fontWeight = FontWeight.Bold)
        }
        Text("›", color = palette.textMuted, fontSize = 16.sp)
    }
}

/**
 * 灯效二级页：单个灯效的独立配色面板 + 参数。
 *
 * T-001：三色（背景 / 主色 / 副色）全部由用户自定，走固件 `set_light_pal`：
 * - 「预览」persist=false，只改车端 RAM，用来边调边看；
 * - 「保存」persist=true，写车端 NVS，重启保留；
 * - 「恢复默认」reset=true + persist=true，只重置这一套灯效的出厂三色。
 *
 * 颜色选择器不引第三方依赖：16 个预设色点定色相 + 饱和 / 明度两个滑条微调。
 * 为什么不给色相滑条：卡片内容宽 168dp，三根 0..360 的滑条会挤掉色板，
 * 而色板本身已经覆盖了用户能说出口的所有颜色，色相用点选比拖滑条快得多。
 *
 * 「运动 / 状态映射」这一段只读：它是固件里每个 renderXxxUpgraded() 的行为，
 * 协议没有对应字段，App 改了也不会生效，所以只展示不给改。
 */
@Composable
private fun LightingModeDetail(
    mode: Int,
    palette: CockpitPalette,
    lightMode: Int,
    lightBright: Int,
    customColorHex: String,
    customPattern: Int,
    customSpeed: Int,
    safetyState: SafetyState,
    modePalettes: Map<Int, List<String>>,
    onSaveLightingAsDefault: () -> Unit,
    onBack: () -> Unit,
    onLightChange: (Int?, Int, String, Int, Int) -> Unit,
    onModePalette: (Int?, String?, String?, String?, Boolean, Boolean) -> Unit
) {
    val modeName = CarProtocolConfig.LIGHT_MODE_NAMES.getOrElse(mode) { "灯效 $mode" }
    // 面板状态全部是本地草稿：改色不下发，只有「预览 / 保存 / 恢复默认」三个按钮才碰网络
    var panel by remember(mode) { mutableStateOf(palettePanelInit(modePalettes, mode)) }
    var resetHint by remember(mode) { mutableStateOf("") }
    // 车端 cfg 回读可能晚于用户点进详情：用户还没改过就跟着刷新，改过就不打断他的草稿
    LaunchedEffect(mode, modePalettes[mode]) {
        if (!panel.dirty) {
            panel = palettePanelInit(modePalettes, mode).copy(openSlot = panel.openSlot)
        }
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        DrawerChip("‹ 返回", false, palette, onClick = onBack)
        Text(modeName, color = palette.textPrimary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        if (mode == lightMode) {
            Text("车上使用中", color = palette.accent, fontSize = 9.sp, fontWeight = FontWeight.Bold)
        }
    }

    LightingSafetyOverrideNotice(safetyState, palette)

    // ---- T-001 独立配色面板（0..11 全部适用，含「4 自定义」）----
    DrawerSectionTitle("此灯效配色（背景 / 主色 / 副色）", palette)
    Text(
        text = "点一行展开调色：色板定色相，饱和 / 明度微调。\n" +
            "先「预览」看效果，满意再「保存」写进车端。",
        color = palette.textMuted,
        fontSize = 9.sp,
        lineHeight = 11.sp
    )
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        PaletteSlot.ordered.forEach { slot ->
            val hex = panel.draft.hexOf(slot)
            val open = panel.openSlot == slot
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = LightPaletteTokens.rowMinHeight)
                    .clip(RoundedCornerShape(palette.cornerRadius))
                    .background(if (open) palette.accentSoft else palette.chipIdleBg)
                    .clickable(role = Role.Button) { panel = palettePanelToggle(panel, slot) }
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = slot.shortLabel,
                    color = palette.textPrimary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.width(LightPaletteTokens.labelWidth)
                )
                Box(
                    Modifier
                        .size(LightPaletteTokens.slotChip)
                        .clip(RoundedCornerShape(3.dp))
                        .background(parseHexColor(hex, palette.accent))
                        .border(1.dp, palette.panelBorder, RoundedCornerShape(3.dp))
                )
                Text(hex, color = palette.textMuted, fontSize = 10.sp, modifier = Modifier.weight(1f))
                Text(if (open) "▴" else "▾", color = palette.accent, fontSize = 12.sp)
            }
            if (open) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = LightPaletteTokens.expandIndent, bottom = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    // 16 色按每排 4 个排 4 排：4×34=136dp，扣掉缩进后仍塞得进 168dp 内容宽
                    PaletteSwatchHexes.chunked(4).forEach { chunk ->
                        Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                            chunk.forEach { swatch ->
                                val on = normalizeHex(swatch) == normalizeHex(hex)
                                Box(
                                    modifier = Modifier
                                        .size(LightPaletteTokens.swatchCell)
                                        .clickable(role = Role.Button) {
                                            panel = palettePanelPickSwatch(panel, swatch)
                                        },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Box(
                                        Modifier
                                            .size(LightPaletteTokens.swatchDot)
                                            .clip(CircleShape)
                                            .background(parseHexColor(swatch, palette.accent))
                                            .border(
                                                if (on) LightPaletteTokens.swatchRing else 1.dp,
                                                if (on) palette.textPrimary else palette.panelBorder,
                                                CircleShape
                                            )
                                    )
                                }
                            }
                        }
                    }
                    val hsv = hexToHsv(hex)
                    Text(
                        text = "饱和 ${(hsv.saturation * 100f).roundToInt()}%" +
                            " · 明度 ${(hsv.value * 100f).roundToInt()}%",
                        color = palette.textMuted,
                        fontSize = 9.sp
                    )
                    // 两根滑条都是纯本地状态：拖动只重画，不产生任何网络包
                    Slider(
                        value = hsv.saturation,
                        onValueChange = { panel = palettePanelSetHsv(panel, slot, it, hsv.value) },
                        valueRange = 0f..1f,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Slider(
                        value = hsv.value,
                        onValueChange = { panel = palettePanelSetHsv(panel, slot, hsv.saturation, it) },
                        valueRange = 0f..1f,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }
    }

    // 只读：这套灯效在固件里怎么动、跟着哪些车辆状态变
    DrawerSectionTitle("运动 / 状态映射（只读）", palette)
    Text(
        text = lightMotionSummaryFor(mode),
        color = palette.textMuted,
        fontSize = 9.sp,
        lineHeight = 11.sp
    )

    // ---- 三个动作按钮 ----
    DrawerSectionTitle("预览 / 保存 / 恢复", palette)
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        DrawerChip("预览", false, palette, minWidth = MinTouchTarget) {
            onModePalette(
                mode,
                panel.draft.bg,
                panel.draft.primary,
                panel.draft.secondary,
                false,
                false
            )
            resetHint = "已预览：只改车端 RAM，不写 NVS；重新上电会回到上次保存的颜色。"
        }
        DrawerChip(
            text = if (panel.dirty) "保存 *" else "保存",
            active = panel.dirty,
            palette = palette,
            minWidth = MinTouchTarget
        ) {
            onModePalette(
                mode,
                panel.draft.bg,
                panel.draft.primary,
                panel.draft.secondary,
                false,
                true
            )
            panel = palettePanelMarkSaved(panel)
            resetHint = "已保存灯效 $mode 的三色到车端 NVS（重启保留）。"
        }
    }
    if (panel.dirty) {
        Text("有未保存的改动（草稿 ≠ 车端）", color = palette.warn, fontSize = 9.sp)
    }

    if (mode == 4) {
        // 保留原有 5 个预设色块：模式 4 的主色必须立即下发，否则车端颜色不会跟着变
        DrawerSectionTitle("自定义主色（立即下发）", palette)
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            listOf("#00D4FF" to "青色", "#FFD600" to "黄色", "#FF3366" to "红色", "#00FF88" to "绿色", "#FFFFFF" to "白色")
                .forEach { (hex, name) ->
                    DrawerChip(name, customColorHex.equals(hex, ignoreCase = true), palette) {
                        onLightChange(null, lightBright, hex, customPattern, customSpeed)
                    }
                }
        }
        Text(
            "灯效 4 同时受两条通道影响：上面这套三色板（set_light_pal）优先于这里的主色。",
            color = palette.textMuted,
            fontSize = 9.sp,
            lineHeight = 11.sp
        )
    }

    if (mode == 4) {
        Text("速度: $customSpeed / 10", color = palette.textPrimary, fontSize = 11.sp)
        ThrottledSlider(
            value = customSpeed.toFloat(),
            valueRange = 1f..10f,
            steps = 8,
            onChange = { onLightChange(null, lightBright, customColorHex, customPattern, it.toInt()) }
        )
        DrawerSectionTitle("图案（0 常亮 / 1 呼吸 / 2 流水 / 3 彩虹）", palette)
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            listOf("常亮", "呼吸", "流水", "彩虹").forEachIndexed { p, label ->
                DrawerChip(label, customPattern == p, palette) {
                    onLightChange(null, lightBright, customColorHex, p, customSpeed)
                }
            }
        }
    } else {
        Text("速度：此灯效速度由固件决定", color = palette.textMuted, fontSize = 10.sp)
    }

    // D6：亮度是全局参数，放在「本灯效专属」的图案/速度之后，避免打断专属设置。
    Text("亮度: $lightBright / 255", color = palette.textPrimary, fontSize = 11.sp)
    // 亮度对所有灯效都生效（D2）；下发一律带「4 自定义」主色，防止覆盖车端自定义色
    ThrottledSlider(
        value = lightBright.toFloat(),
        valueRange = 0f..255f,
        onChange = { onLightChange(null, it.toInt(), customColorHex, customPattern, customSpeed) }
    )

    // D6：恢复默认属于「本灯效」的重置，放在页尾与其它保存动作同区，不再夹在预览/保存中间。
    DrawerSectionTitle("保存 / 恢复", palette)
    DrawerChip("恢复默认", false, palette) {
        // reset=true 只重置这一套；persist=true 让它真正写回 NVS
        onModePalette(mode, null, null, null, true, true)
        panel = palettePanelReset(panel, mode)
        resetHint = "已恢复灯效 $mode 的出厂三色（已下发车端并写入 NVS）。"
    }
    if (mode == 4) {
        // 只重置模式 4 的「主色 / 图案 / 速度」参数；三色板的重置在上面的「恢复默认」里
        DrawerChip("恢复自定义参数", false, palette) {
            onLightChange(null, lightBright, "#00D4FF", 1, 5)
            resetHint = "已恢复自定义颜色 / 图案 / 速度（未写入车端 NVS）"
        }
    }
    if (resetHint.isNotEmpty()) {
        Text(resetHint, color = palette.textMuted, fontSize = 10.sp)
    }
}

@Composable
private fun LightingDrawerTab(
    palette: CockpitPalette,
    showLighting: Boolean = true,
    showMatrix: Boolean = true,
    @Suppress("unused") simLayer: Int,
    lightMode: Int,
    lightBright: Int,
    customColorHex: String,
    customPattern: Int,
    customSpeed: Int,
    matrixRows: List<String>,
    matrixColorHex: String,
    matrixEnabled: Boolean,
    safetyState: SafetyState,
    @Suppress("unused") onSimLayerSelect: (Int) -> Unit,
    onLightChange: (Int?, Int, String, Int, Int) -> Unit,
    onApplyRecommendedLighting: () -> Unit,
    onSaveLightingAsDefault: () -> Unit,
    modeLightBinds: List<Int>,
    onBindModeLight: (Int, Int) -> Unit,
    onEnterDetail: () -> Unit = {},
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
    onMatrixApplyCustom: (Boolean, String, List<String>) -> Unit,
    // ---- D3.3 11 状态预览输入（全部给默认值：老调用点不改也能编译）----
    vbat: Float = 0f,
    turnMode: Int = 0,
    touchBrake: Boolean = false,
    touchHandbrake: Boolean = false,
    avgWheelRpm: Float = 0f,
    yawRate: Float = 0f,
    slipAngle: Float = 0f,
    armed: Boolean = false,
    estopActive: Boolean = false
) {
    // 规格 D3：null = 灯效列表页，非 null = 对应编号的二级页。
    // 切 tab / 关抽屉时本 composable 被移出组合，remember 状态自动清零；
    // 段轴在「灯效 / 灯语」之间切换时仍在 tab 0，这里按可见性兜底回列表页。
    var detailMode by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(showLighting, showMatrix) { detailMode = null }
    // 二级页先消费系统返回键：按一次回列表页，再按一次才交给根屏关抽屉
    BackHandler(enabled = detailMode != null) { detailMode = null }
    val detail = detailMode

    if (showLighting && detail != null) {
        LightingModeDetail(
            mode = detail,
            palette = palette,
            lightMode = lightMode,
            lightBright = lightBright,
            customColorHex = customColorHex,
            customPattern = customPattern,
            customSpeed = customSpeed,
            safetyState = safetyState,
            modePalettes = modePalettes,
            onSaveLightingAsDefault = onSaveLightingAsDefault,
            onBack = { detailMode = null },
            onLightChange = onLightChange,
            onModePalette = onModePalette
        )
    }

    // 列表页：安全覆盖提示 / 推荐与保存 / 模式绑定 / 灯效列表 / 全局亮度 / 尾灯灯语
    if (showLighting && detail == null) {
    // 批次 5：安全覆盖提示（只读）。LOCKED / FAULT_LATCHED 期间灯效被 L5b/L7 接管，
    // 下面的滑条与灯效按钮改的是"已保存的设定"，解锁或解除故障后才生效；
    // 覆盖层绝不回写车端 NVS，也不会被这里的改动改写。二级页复用同一段文案。
    LightingSafetyOverrideNotice(safetyState, palette)

    // D6：规格里的「当前灯效」卡——编号 + 名称 + 三色点 + 亮度，一眼看清车端在用哪套。
    val (curNum, curText) = splitLightModeLabel(
        CarProtocolConfig.LIGHT_MODE_NAMES.getOrElse(lightMode) { "" }
    )
    val currentModeNum = curNum ?: lightMode
    val currentModeLabel = curText.ifEmpty { "灯效 $lightMode" }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = "#$currentModeNum",
            color = palette.accent,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold
        )
        Text(
            text = currentModeLabel,
            color = palette.textPrimary,
            fontSize = 12.sp,
            maxLines = 1,
            modifier = Modifier.weight(1f)
        )
        Text("亮度 $lightBright", color = palette.textMuted, fontSize = 10.sp)
    }

    // 批次 8 / 用户 2026-12-12：只读说明压成两行小字——纵向空间优先留给设置项。
    // 细节（软刹≠脚刹、手刹优先级、切模式不覆盖）挪到 docs/UI-T003-A-抽屉重排方案.md。
    Text(
        text = "驾驶模式决定推荐基灯，灯效可另选；锁车=冷蓝呼吸、故障=全红 2Hz、低电=四角红闪。\n" +
            "切模式不会覆盖你保存的灯效。",
        color = palette.textMuted,
        fontSize = 9.sp,
        lineHeight = 11.sp
    )
    // v2.3.1：三个模式的灯效绑定（点一下在 0..11 里循环，同时写入 App 本地与车端 NVS）
    DrawerSectionTitle("模式灯效绑定（点一下在灯效 0..11 里循环，App 与小车各存一份）", palette)
    DriveModePreset.VISIBLE_MODES.forEach { preset ->
        val dm = preset.mode
        val bind = modeLightBinds.getOrNull(dm) ?: -1
        val label = if (bind < 0) "未绑定" else "灯效 $bind"
        DrawerChip(
            text = "${preset.displayName} → $label",
            active = bind >= 0,
            palette = palette,
            onClick = {
                // 未绑定 → 0；已是 11（12 套灯效里可绑定的最后一套）→ 回到未绑定；其余 +1
                val next = when {
                    bind < 0 -> 0
                    bind >= 12 -> -1
                    else -> bind + 1
                }
                onBindModeLight(dm, next)
            }
        )
    }

    // 规格 D3.3：11 状态映射预览。自动层按优先级实时判定；
    // 点 chip 进入手动查看，3 秒无操作或再点「当前」回到自动；切换/再次点击 chip 都重启计时。
    // simLayer / onSimLayerSelect 保留兼容根屏调用，但不再参与这里的预览判定。
    var manualPreview by remember { mutableStateOf<LightPreviewState?>(null) }
    var manualSeq by remember { mutableIntStateOf(0) }
    // T-002：低电迟滞（10.2V 触发 / 10.6V 恢复），避免电压在阈值附近抖动导致预览闪红灯。
    var lowBatteryLatched by remember { mutableStateOf(false) }
    LaunchedEffect(vbat) {
        lowBatteryLatched = when {
            vbat <= 1.0f -> false          // 台架 0V：固件同样忽略
            vbat < 10.2f -> true
            vbat >= 10.6f -> false
            else -> lowBatteryLatched
        }
    }
    val autoPreview = resolveLightPreviewState(
        safetyState = safetyState,
        estopActive = estopActive,
        lowBatteryLatched = lowBatteryLatched,
        turnMode = turnMode,
        touchBrake = touchBrake,
        touchHandbrake = touchHandbrake,
        avgWheelRpm = avgWheelRpm,
        yawRate = yawRate,
        slipAngle = slipAngle,
        armed = armed
    )
    LaunchedEffect(manualPreview, manualSeq) {
        if (manualPreview != null) {
            delay(3000)
            manualPreview = null
        }
    }
    val previewState = manualPreview ?: autoPreview
    DrawerSectionTitle("车端状态映射 (D3.3 · 11 状态) · 三区点阵预览", palette)
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        DrawerChip("当前", manualPreview == null, palette, minWidth = MinTouchTarget) {
            manualPreview = null
        }
        LightPreviewState.values().forEach { s ->
            DrawerChip(s.label, manualPreview == s, palette, minWidth = MinTouchTarget) {
                manualPreview = s
                manualSeq++
            }
        }
    }
    // 三色取当前灯效的固件配色/内置表；解析失败时分别回落到枚举里集中的默认色。
    // mode 4 一律用本机自定义色推导：车端 set_light 只写 uiCfg.lightColor，从不回写 gModePal[4]，
    // 回读到的仍是出厂 #00D4FF，照读会把用户选的颜色盖掉。
    // 其余 mode：回读已是 [底,主,辅]（CarNetworkClient.kt:583-587），只有兜底需要从 [主,辅,底] 重排。
    val previewHexes = if (lightMode == 4) {
        modeColorsFor(lightMode, customColorHex).let { c -> listOf(c[2], c[0], c[1]) }
    } else {
        modePalettes[lightMode]
            ?: modeColorsFor(lightMode, customColorHex).let { c -> listOf(c[2], c[0], c[1]) }
    }
    val previewBg = parseHexColor(previewHexes.getOrNull(0) ?: "", LightPreviewState.STANDBY.color)
    val previewPri = parseHexColor(previewHexes.getOrNull(1) ?: "", LightPreviewState.FORWARD.color)
    val previewSec = parseHexColor(previewHexes.getOrNull(2) ?: "", LightPreviewState.FORWARD.color)
    TriZoneLedPreview(
        palette = palette,
        state = previewState,
        // 手动查看「双闪/转向」而车端 turnMode==0 时按双闪双侧画，避免整屏全灭。
        turnMode = if (previewState == LightPreviewState.TURN && turnMode == 0) 3 else turnMode,
        bgColor = previewBg,
        primaryColor = previewPri,
        secondaryColor = previewSec
    )
    val previewSource = if (manualPreview != null) "手动查看" else "自动判定"
    Text(
        text = "$previewSource · ${previewState.label}：${previewState.note}",
        color = palette.textMuted,
        fontSize = 10.sp
    )

    // 2. 灯效列表（规格 D3.1 / D5）：12 项整行可点、单列、每项 ≥56dp。
    // 用户 2026-12-12：第一次点「选中并让车上立刻亮出来」，第二次点同一项才进详情，
    // 避免只想换灯效时被强制跳进二级页。
    DrawerSectionTitle("灯效列表（首次点击选中并上车，再次点击进入详情）", palette)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        CarProtocolConfig.LIGHT_MODE_NAMES.forEachIndexed { n, rawName ->
            // 列表名自带「0 」前缀，徽标已经显示编号了，这里剥掉避免「0 0 穹光呼吸」
            val (labelNum, labelText) = splitLightModeLabel(rawName)
            LightingModeRow(
                mode = n,
                name = labelText.ifEmpty { (labelNum ?: n).toString() },
                // 优先用用户自定三色；注意顺序差：[bg,primary,secondary] → 行内展示的 [主,辅,底]
                colors = modePalettes[n]?.let { p ->
                    listOf(p.getOrElse(1) { "#000000" }, p.getOrElse(2) { "#000000" }, p.getOrElse(0) { "#000000" })
                } ?: modeColorsFor(n, customColorHex),
                inUse = lightMode == n,
                palette = palette
            ) {
                // 规格 D4 关键注意：下发必须恒带「4 自定义」主色，
                // 否则会把车端保存的自定义颜色覆盖成当前灯效的本地预览色
                if (n != lightMode) {
                    // 第一次点：只是选中并把灯效下发到车，不跳详情
                    onLightChange(n, lightBright, customColorHex, customPattern, customSpeed)
                } else {
                    // 第二次点同一项：进二级页调这条灯效的配色/参数
                    detailMode = n
                    onEnterDetail()
                }
            }
        }
    }

    DrawerSectionTitle("全局亮度 $lightBright / 255（所有灯效共用）", palette)
    // [P1-7] 原来 onValueChange 每一帧（120Hz）都发一次 cfg 到车端，拖一次亮度≈上百个 UDP 包。
    ThrottledSlider(
        value = lightBright.toFloat(),
        valueRange = 0f..255f,
        onChange = { onLightChange(null, it.toInt(), customColorHex, customPattern, customSpeed) }
    )

    // 规格 D3：自定义参数、每模式配色已搬到二级页，列表页只保留全局亮度；
    // 开关/滑块下发统一带 customColorHex，避免覆盖车端保存的自定义色。

    // 用户 2026-12-12：窄卡片里两个 chip 各占一行太吃高度，并排各占一半；
    // D6 顺序修正：这两个动作属于「全局」，放在亮度之后而非模式绑定之前。
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        DrawerChip("应用推荐", false, palette, minWidth = 88.dp, onClick = onApplyRecommendedLighting)
        DrawerChip("保存默认", false, palette, minWidth = 88.dp, onClick = onSaveLightingAsDefault)
    }

    }

    if (showMatrix) {
    // 4. 尾灯 4×18 像素灯语（预设 + 可点击手绘画板）
    DrawerSectionTitle("尾灯 4×18 像素灯语（预设 + 点击格点手绘）", palette)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        MatrixPresets.PRESETS.keys.forEach { sign ->
            DrawerChip(sign, false, palette) { onMatrixPreset(sign) }
        }
    }
    val matColor = parseHexColor(matrixColorHex, palette.accent)
    // T-003：卡片内宽只有 168dp，18 列等比缩放会把每格压到 ~6.8dp（≈1.8mm），
    // 而这是全站唯一「逐格点选」的控件。改成定尺寸格点 + 整板横向滚动：
    // 一次可见约 10 格，手感与改动前（15dp）一致，交互语义不变。
    val matrixScroll = rememberScrollState()
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(palette.cornerRadius))
            .background(Color(0xFF090C12))
            .border(1.dp, palette.panelBorder, RoundedCornerShape(palette.cornerRadius))
            .padding(6.dp)
            .horizontalScroll(matrixScroll),
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        for (r in 0 until MatrixPresets.ROWS) {
            val line = matrixRows.getOrElse(r) { "0".repeat(MatrixPresets.COLS) }
            Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                for (c in 0 until MatrixPresets.COLS) {
                    val lit = line.getOrNull(c) == '1'
                    Box(
                        modifier = Modifier
                            .size(14.dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(if (lit) matColor else Color(0xFF1D2430))
                            .clickable { onMatrixToggleCell(r, c) }
                    )
                }
            }
        }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        DrawerChip("下发手绘灯语", matrixEnabled, palette) {
            onMatrixApplyCustom(true, matrixColorHex, matrixRows)
        }
        DrawerChip("关闭灯语", !matrixEnabled, palette) {
            onMatrixApplyCustom(false, matrixColorHex, MatrixPresets.EMPTY)
        }
    }
    }
}

/**
 * 规格 D3.3：11 个预览状态，声明顺序即判定优先级。
 * 颜色集中在本枚举，组件内不再散落 Color(0xFF…) 字面量；能复用语义色的直接复用 LightingStateColors。
 */
private enum class LightPreviewState(val label: String, val color: Color, val note: String) {
    FAULT("故障", Color(0xFFE23B4A), "车端安全态/急停，全车红静态亮相，确定性映射"),
    LOCKED("锁定", LightingStateColors.locked, "车端安全态，冷蓝灰呼吸取中间亮度，确定性映射"),
    LOW_BATTERY("低电", LightingStateColors.lowBattery, "车端电压 < 10.2V 触发四角红、≥ 10.6V 恢复（L6 迟滞）"),
    TURN("双闪/转向", LightingStateColors.turn, "按本机输入预览，车端未回传；双闪双侧、转向单侧外侧"),
    SOFT_BRAKE("软刹", LightingStateColors.brake, "车端安全态，后排大红、外侧让位转向，确定性映射"),
    BRAKE("刹车", LightingStateColors.brake, "按本机刹车输入预览，车端未回传；后排大红"),
    HANDBRAKE("手刹", LightingStateColors.handbrake, "按本机手刹输入预览，车端未回传；后排中下琥珀"),
    REVERSE("倒车", LightingStateColors.reverse, "按车端轮速均值近似（< -20rpm），后排两块冷白"),
    SLIP("打滑", LightingStateColors.slip, "按车端遥测近似（|yaw| > 25 或 |slip| > 8），后排箭阵"),
    FORWARD("前进", Color(0xFFC4A574), "按车端轮速近似（> 20rpm），取当前灯效主色；无自定义时用 #C4A574"),
    STANDBY("待机", Color(0xFF8A8378), "按 ARMED 与轮速近似（|rpm| <= 20），弱基灯");
}

/** D3.3 自动选中：按优先级取当前能判定的最高层；都没命中时按待机弱基灯兜底。 */
private fun resolveLightPreviewState(
    safetyState: SafetyState,
    estopActive: Boolean,
    lowBatteryLatched: Boolean,
    turnMode: Int,
    touchBrake: Boolean,
    touchHandbrake: Boolean,
    avgWheelRpm: Float,
    yawRate: Float,
    slipAngle: Float,
    armed: Boolean
): LightPreviewState = when {
    safetyState == SafetyState.FAULT_LATCHED || estopActive -> LightPreviewState.FAULT
    safetyState == SafetyState.LOCKED -> LightPreviewState.LOCKED
    // 低电用锁存值传入（10.2 触发 / 10.6 恢复），与固件 L6 迟滞一致；
    // 固件用 vbatV > 1.0f 忽略台架 0V，迟滞状态机在调用点同样带这个门槛。
    lowBatteryLatched -> LightPreviewState.LOW_BATTERY
    // T-002 优先级按固件叠层 L4b（刹车/手刹）> L4（软刹）> L3（转向）：
    // 转向层在固件里要给刹车让位，预览不能再让 TURN 盖住刹车。
    touchBrake -> LightPreviewState.BRAKE
    touchHandbrake -> LightPreviewState.HANDBRAKE
    safetyState == SafetyState.SOFT_BRAKE -> LightPreviewState.SOFT_BRAKE
    turnMode == 3 || turnMode == 1 || turnMode == 2 -> LightPreviewState.TURN
    avgWheelRpm < -20f -> LightPreviewState.REVERSE
    abs(yawRate) > 25f || abs(slipAngle) > 8f -> LightPreviewState.SLIP
    avgWheelRpm > 20f -> LightPreviewState.FORWARD
    armed && abs(avgWheelRpm) <= 20f -> LightPreviewState.STANDBY
    else -> LightPreviewState.STANDBY
}

/** D3.3 三区点阵：按状态点亮不同格，未点亮格统一用 palette.previewCellOff。 */
@Composable
private fun TriZoneLedPreview(
    palette: CockpitPalette,
    state: LightPreviewState,
    turnMode: Int,
    bgColor: Color,
    primaryColor: Color,
    secondaryColor: Color
) {
    val off = palette.previewCellOff
    val front = Array(16) { off }
    val sideTop = Array(16) { off }
    val sideBottom = Array(16) { off }
    val tail = Array(4) { Array(18) { off } }

    fun fillAll(color: Color) {
        for (i in front.indices) {
            front[i] = color
            sideTop[i] = color
            sideBottom[i] = color
        }
        for (r in tail.indices) for (c in tail[r].indices) tail[r][c] = color
    }

    when (state) {
        LightPreviewState.FAULT -> fillAll(state.color) // 全车红，静态亮相
        LightPreviewState.LOCKED -> fillAll(state.color.copy(alpha = 0.5f)) // 暗呼吸取中间亮度
        LightPreviewState.LOW_BATTERY -> {
            // 四角红：前灯条两端 + 尾灯四角，中间不亮
            for (i in listOf(0, 1, 14, 15)) {
                front[i] = state.color
                sideTop[i] = state.color
                sideBottom[i] = state.color
            }
            for (r in listOf(0, 3)) for (c in listOf(0, 1, 16, 17)) tail[r][c] = state.color
        }
        LightPreviewState.TURN -> {
            // 双闪=左右外侧同亮；转向=单侧外侧
            val left = turnMode == 1 || turnMode == 3
            val right = turnMode == 2 || turnMode == 3
            if (left) {
                for (i in 0 until 4) {
                    front[i] = state.color
                    sideTop[i] = state.color
                    sideBottom[i] = state.color
                }
                for (r in 0 until 4) for (c in 0 until 4) tail[r][c] = state.color
            }
            if (right) {
                for (i in 12 until 16) {
                    front[i] = state.color
                    sideTop[i] = state.color
                    sideBottom[i] = state.color
                }
                for (r in 0 until 4) for (c in 14 until 18) tail[r][c] = state.color
            }
        }
        LightPreviewState.SOFT_BRAKE -> {
            // 后排大红，外侧让位转向灯
            for (r in 0 until 4) for (c in 3..14) tail[r][c] = state.color
        }
        LightPreviewState.BRAKE -> {
            // 脚刹：后排整片大红
            for (r in 0 until 4) for (c in 0 until 18) tail[r][c] = state.color
        }
        LightPreviewState.HANDBRAKE -> {
            // 手刹：后排中下琥珀
            for (r in 2..3) for (c in 5..12) tail[r][c] = state.color
        }
        LightPreviewState.REVERSE -> {
            // 后排左右两块冷白
            for (r in 0 until 4) {
                for (c in 2..7) tail[r][c] = state.color
                for (c in 10..15) tail[r][c] = state.color
            }
        }
        LightPreviewState.SLIP -> {
            // 后排箭阵：三组左右指向的箭头
            for (r in 0 until 4) for (k in 0 until 3) {
                val left = 2 + k * 5 + r
                val right = 15 - k * 5 - r
                if (left in 0 until 18) tail[r][left] = state.color
                if (right in 0 until 18) tail[r][right] = state.color
            }
        }
        LightPreviewState.FORWARD -> {
            // 当前灯效行驶态：前=主色，上侧=辅色，下侧=底色，尾=主色降亮
            for (i in front.indices) {
                front[i] = primaryColor
                sideTop[i] = secondaryColor
                sideBottom[i] = bgColor
            }
            for (r in 0 until 4) for (c in 0 until 18) tail[r][c] = primaryColor.copy(alpha = 0.85f)
        }
        LightPreviewState.STANDBY -> fillAll(state.color.copy(alpha = 0.22f)) // 弱基灯
    }

    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(74.dp)
            .clip(RoundedCornerShape(palette.cornerRadius))
            .background(palette.previewWell)
            .border(1.dp, palette.panelBorder, RoundedCornerShape(palette.cornerRadius))
            .padding(6.dp)
    ) {
        // 1×16 前灯条
        val frontStep = size.width / 16f
        for (i in 0 until 16) {
            drawRect(front[i], topLeft = Offset(i * frontStep + 1f, 2f), size = Size(frontStep - 2f, 6f))
        }
        // 2×16 左右底盘灯条
        for (i in 0 until 16) {
            drawRect(sideTop[i], topLeft = Offset(i * frontStep + 1f, 14f), size = Size(frontStep - 2f, 4f))
            drawRect(sideBottom[i], topLeft = Offset(i * frontStep + 1f, 21f), size = Size(frontStep - 2f, 4f))
        }
        // 4×18 尾灯点阵
        val cellW = size.width / 18f
        val cellH = (size.height - 30f) / 4f
        for (r in 0 until 4) {
            for (c in 0 until 18) {
                drawRect(
                    color = tail[r][c],
                    topLeft = Offset(c * cellW + 1f, 30f + r * cellH + 1f),
                    size = Size(cellW - 2f, cellH - 2f)
                )
            }
        }
    }
}

@Composable
private fun PeripheralsDrawerTab(
    palette: CockpitPalette,
    telemetry: TelemetryState,
    pivotCenter: Int,
    fanDuty: Int,
    tsmGain: Int,
    torqueFrontPct: Int,
    onSelectPivot: (Int) -> Unit,
    onHornShort: () -> Unit,
    onHornLong: () -> Unit,
    onHornWarn: () -> Unit,
    onPlaySong: () -> Unit,
    onPlayBuzzerSeq: (List<Pair<Int, Int>>) -> Unit,
    buzzerImport: BuzzerImportState,
    buzzerStream: BuzzerStreamState,
    onImportMidi: () -> Unit,
    onPickMidiTrack: (Int) -> Unit,
    onPreviewBuzzer: (List<BuzzerNote>) -> Unit,
    onStopBuzzerPreview: () -> Unit,
    onSendBuzzerStream: (List<BuzzerNote>) -> Unit,
    onSendBuzzerAbort: () -> Unit,
    songList: SongListState,
    onSongSave: (Int, String, List<BuzzerNote>) -> Unit,
    onSongPlay: (Int) -> Unit,
    onSongDelete: (Int) -> Unit,
    onSongRefresh: () -> Unit,
    onFanChange: (Int) -> Unit,
    onTsmChange: (Int) -> Unit,
    onTorqueChange: (Int) -> Unit,
    onHeadlessZero: () -> Unit
) {
    var customSeqText by remember { mutableStateOf("523:160,659:160,784:200,0:40,1047:300") }
    var seqFeedback by remember { mutableStateOf<String?>(null) }
    // 点了「存到槽位」后置 true，等车端 ack 回来用它覆盖 seqFeedback
    var pendingSongAck by remember { mutableStateOf(false) }
    // 提交那一刻的原始音数。ack 只带落盘数，若不记这个数，「共 800 音」的对比会在
    // ack 回来后丢掉（bot 2026-12-10 指出的瑕疵，本批顺手修掉）
    var pendingSongTotal by remember { mutableStateOf(0) }

    // 车端 ack 到达后，用真实的落盘音数覆盖「已提交」那句（车端才是唯一事实来源）
    LaunchedEffect(songList.revision) {
        val s = songList.status
        // 只消费「存盘」相关的结果：列表/播放/删除的 ack 不该覆盖刚提交的保存提示
        if (pendingSongAck && s != null && (s.startsWith("已保存到槽位") || s.startsWith("车端歌单操作失败"))) {
            // 超出车端容量时保留「发出 N / 共 M」的对照，不整句覆盖掉（M 只能来自提交时的原始音数）
            val cap = CarNetworkClient.MAX_SONG_NOTES
            seqFeedback = if (pendingSongTotal > cap && s.startsWith("已保存到槽位")) {
                "$s（提交 ${pendingSongTotal} 音，车端只存前 $cap 音）"
            } else {
                s
            }
            pendingSongAck = false
        }
    }

    /**
     * 反馈文案是否为错误态。
     *
     * 2026-12-10 评审：原先靠 `startsWith("解析失败")` 单点判断，保存/播放/删除失败
     * 都会被渲染成绿色「成功」。这里覆盖解析、提交、保存、失败、错误、超限几类前缀。
     */
    fun isFeedbackError(text: String): Boolean {
        val heads = arrayOf("解析失败", "失败", "错误", "超出", "槽位必须", "车端歌单操作失败")
        return heads.any { text.startsWith(it) }
    }

    // 三种格式统一入口：解析成功回调音符列表，失败把中文原因写进 seqFeedback
    fun parseText(text: String, onOk: (List<BuzzerNote>) -> Unit) {
        try {
            val notes = BuzzerTextParser.parse(text)
            if (notes.isEmpty()) {
                seqFeedback = "解析失败：没有解析到音符"
                return
            }
            val totalMs = notes.sumOf { it.durationMs.toLong() }
            seqFeedback = "解析到 ${notes.size} 个音，约 ${"%.1f".format(totalMs / 1000.0)} 秒"
            onOk(notes)
        } catch (e: Exception) {
            seqFeedback = "解析失败：${e.message ?: "格式不支持"}"
        }
    }

    val buzzerPresets = remember {
        listOf(
            "礼貌双响" to "1400:90,0:70,1400:110",
            "开机升调" to "523:120,659:120,784:140,1047:240",
            "小星星" to "523:180,523:180,784:180,784:180,880:180,880:180,784:320",
            "赛场提示" to "880:100,0:80,880:100,0:80,1760:260"
        )
    }
    val pianoKeys = remember {
        listOf(
            "C5" to 523, "D5" to 587, "E5" to 659, "F5" to 698,
            "G5" to 784, "A5" to 880, "B5" to 988, "C6" to 1047, "休" to 0
        )
    }

    Text("喇叭与音乐（内置《春日影》+ 自定义音符）", color = palette.textPrimary, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
    Text(
        "文本支持三种格式：①频率:时长（523:160,659:160）②简谱（1 2 3 5 | 6 5 3 -，' 升八度 , 降八度 _ 半拍 - 延长，1=C5）③JSON。" +
            "超过 32 个音自动走流式下发（车端边播边收，单首最多 ${BuzzerTextParser.MAX_SONG_NOTES} 音；" +
            "旧固件降级到一次性下发时只发前 128 音，存到车端槽位最多 240 音）。",
        color = palette.textMuted,
        fontSize = 9.sp
    )
    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        DrawerChip("短鸣", false, palette, onClick = onHornShort)
        DrawerChip("长鸣", false, palette, onClick = onHornLong)
        DrawerChip("双鸣", false, palette, onClick = onHornWarn)
        DrawerChip("《春日影》", true, palette, onClick = onPlaySong)
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        DrawerChip(if (buzzerImport.busy) "解析中…" else "导入 .mid", false, palette) {
            if (!buzzerImport.busy) onImportMidi()
        }
        DrawerChip("试听", false, palette) {
            parseText(customSeqText) { notes ->
                onPreviewBuzzer(notes)
                seqFeedback = "试听 ${notes.size} 个音（手机合成，车上不下发）"
            }
        }
        DrawerChip("停止", false, palette) {
            onStopBuzzerPreview()
            seqFeedback = "已停止试听；如需停车上的播放请点「中止」"
        }
    }
    if (!buzzerImport.error.isNullOrBlank()) {
        Text("导入失败：${buzzerImport.error}", color = palette.danger, fontSize = 9.sp)
    }
    if (buzzerImport.tracks.isNotEmpty()) {
        Text("MIDI 轨道（点选一条载入到文本框）：", color = palette.textMuted, fontSize = 9.sp)
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            buzzerImport.tracks.forEach { (idx, label) ->
                DrawerChip(label, false, palette) { onPickMidiTrack(idx) }
            }
        }
    }
    LaunchedEffect(buzzerImport.csv) {
        val csv = buzzerImport.csv
        if (!csv.isNullOrBlank()) {
            customSeqText = csv
            seqFeedback = "已载入 MIDI 轨道（可编辑后下发）"
        }
    }
    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        buzzerPresets.forEach { (title, seq) ->
            DrawerChip(title, customSeqText == seq, palette) {
                customSeqText = seq
                seqFeedback = "已载入预设「$title」"
            }
        }
    }
    Text("简易钢琴条（点按追加音符，仍可手动编辑文本）：", color = palette.textMuted, fontSize = 9.sp)
    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        pianoKeys.forEach { (label, freq) ->
            DrawerChip(label, false, palette) {
                val seg = "$freq:180"
                customSeqText = if (customSeqText.isBlank()) seg else "${customSeqText.trimEnd(',')},$seg"
                seqFeedback = null
            }
        }
        DrawerChip("清空", false, palette) {
            customSeqText = ""
            seqFeedback = null
        }
    }
    OutlinedTextField(
        value = customSeqText,
        onValueChange = {
            customSeqText = it
            seqFeedback = null
        },
        label = { Text("曲谱文本（频率:时长 / 简谱 / JSON）", fontSize = 10.sp) },
        minLines = 3,
        maxLines = 6,
        modifier = Modifier.fillMaxWidth()
    )
    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        DrawerChip("下发到车（自动分段/流式）", true, palette) {
            parseText(customSeqText) { notes -> onSendBuzzerStream(notes) }
        }
        DrawerChip("中止播放", false, palette) {
            onStopBuzzerPreview()
            onSendBuzzerAbort()
            seqFeedback = "已请求中止车端播放"
        }
    }
    if (buzzerStream.active || buzzerStream.played > 0) {
        val creditText = if (buzzerStream.credit > 0) "，还可再收 ${buzzerStream.credit} 个" else ""
        val endedText = if (buzzerStream.ended) "，已收完" else ""
        // lastDup 是车端「这批 off 已接受过」的幂等回执——说明刚才发生过一次重发且车端没有重复入环
        val dupText = if (buzzerStream.lastDup) "，已重发同批（车端确认幂等）" else ""
        Text(
            "车端进度：已播 ${buzzerStream.played} 个音" + creditText + endedText + dupText,
            color = palette.ok,
            fontSize = 9.sp
        )
    }
    if (!seqFeedback.isNullOrBlank()) {
        Text(
            seqFeedback!!,
            // 2026-12-10 评审：原来只认「解析失败」前缀，导致保存失败也会显示成绿色。
            color = if (isFeedbackError(seqFeedback!!)) palette.danger else palette.ok,
            fontSize = 10.sp
        )
    }

    // ---- v2.3.1 车端歌单（NVS 1..6 槽位，掉电不丢） ----
    var songSlotText by remember { mutableStateOf("1") }
    var songNameText by remember { mutableStateOf("") }
    Text("车端歌单（存在小车 NVS，掉电不丢）", color = palette.textPrimary, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        OutlinedTextField(
            value = songSlotText,
            onValueChange = { songSlotText = it.filter(Char::isDigit).take(1) },
            label = { Text("槽位") },
            modifier = Modifier.width(72.dp).height(56.dp),
            singleLine = true
        )
        OutlinedTextField(
            value = songNameText,
            onValueChange = { songNameText = it.take(16) },
            label = { Text("歌名", fontSize = 10.sp) },
            modifier = Modifier.weight(1f).height(56.dp),
            singleLine = true
        )
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        DrawerChip("存到槽位", false, palette) {
            val slot = songSlotText.toIntOrNull()
            if (slot == null || slot < 1 || slot > 6) {
                seqFeedback = "槽位必须是 1..6"
            } else {
                parseText(customSeqText) { notes ->
                    val cap = CarNetworkClient.MAX_SONG_NOTES
                    pendingSongAck = true
                    pendingSongTotal = notes.size
                    onSongSave(slot, songNameText.trim(), notes)
                    // 2026-12-10 评审：ack 回来之前保存还没确认，不能写「已提交保存」；
                    // 也不能用完整音数冒充落盘数——车端单首只存前 cap 个。
                    seqFeedback = if (notes.size > cap) {
                        "已提交：槽位 $slot（发出 $cap / 共 ${notes.size} 音，车端单首上限 $cap）"
                    } else {
                        "已提交：槽位 $slot（${notes.size} 音，等待车端确认）"
                    }
                }
            }
        }
        DrawerChip("播放", false, palette) {
            val slot = songSlotText.toIntOrNull()
            if (slot != null && slot in 1..6) onSongPlay(slot) else seqFeedback = "槽位必须是 1..6"
        }
        DrawerChip("删除", false, palette) {
            val slot = songSlotText.toIntOrNull()
            if (slot != null && slot in 1..6) onSongDelete(slot) else seqFeedback = "槽位必须是 1..6"
        }
        DrawerChip("刷新列表", false, palette) { onSongRefresh() }
    }
    if (songList.songs.isNotEmpty()) {
        songList.songs.forEach { s ->
            Text(
                "槽位 ${s.id}：${if (s.name.isBlank()) "(未命名)" else s.name} · ${s.count} 个音",
                color = palette.textMuted,
                fontSize = 9.sp
            )
        }
    }
    if (!songList.status.isNullOrBlank()) {
        // 2026-12-10 评审：这一行原来固定绿色，保存/播放失败会显示成绿色成功。
        Text(
            songList.status!!,
            color = if (isFeedbackError(songList.status!!)) palette.danger else palette.ok,
            fontSize = 9.sp
        )
    }

    Text("散热风扇手动 PWM: $fanDuty%", color = palette.textPrimary, fontSize = 11.sp)
    ThrottledSlider(
        value = fanDuty.toFloat(),
        valueRange = 0f..100f,
        onChange = { onFanChange(it.toInt()) }
    )

    Text(
        if (telemetry.imuOk) "TSM 陀螺仪稳向: $tsmGain%（街道模式默认关闭）" else "TSM 陀螺仪稳向: IMU 离线已自动禁用",
        color = if (telemetry.imuOk) palette.textPrimary else palette.warn,
        fontSize = 11.sp
    )
    ThrottledSlider(
        value = tsmGain.toFloat(),
        valueRange = 0f..100f,
        enabled = telemetry.imuOk,
        onChange = { onTsmChange(it.toInt()) }
    )

    Text("前后扭矩分配: 前 $torqueFrontPct% : 后 ${100 - torqueFrontPct}%", color = palette.textPrimary, fontSize = 11.sp)
    ThrottledSlider(
        value = torqueFrontPct.toFloat(),
        valueRange = 0f..100f,
        onChange = { onTorqueChange(it.toInt()) }
    )
    // 麦轮旋转中心 (onSelectPivot) 与无头航向回正 (onHeadlessZero) 在漂移胎常规 UI 中隐藏，回调与协议实现保留
    @Suppress("UNUSED_EXPRESSION")
    pivotCenter
    @Suppress("UNUSED_EXPRESSION")
    onSelectPivot
    @Suppress("UNUSED_EXPRESSION")
    onHeadlessZero
}

@Composable
private fun MaintenanceDrawerTab(
    palette: CockpitPalette,
    telemetry: TelemetryState,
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
    onUpdateCredentials: (String, String) -> Unit,
    onSelectFirmwareBin: () -> Unit,
    onSelectFirmwareMeta: () -> Unit,
    onStartFirmwareOta: () -> Unit,
    onCheckAppUpdate: () -> Unit,
    onInstallAppUpdate: () -> Unit,
    onCacheFirmware: () -> Unit,
    onStartCachedFirmwareOta: () -> Unit,
    onOpenNetworkSettings: () -> Unit,
    onUseCachedFirmware: () -> Unit
) {
    val telFresh = telemetry.connected && !telemetry.telemetryStale
    val unlocked = telFresh && (telemetry.safetyState == SafetyState.LOCKED || telemetry.safetyState == SafetyState.FAULT_LATCHED)
    var newPin by remember { mutableStateOf("") }
    var newApPass by remember { mutableStateOf("") }
    var credConfirm by remember { mutableStateOf(false) }
    // [R1] 两个 OTA 入口（缓存固件 / 本地文件）各自独立的二次确认态。
    // 共用同一状态时，在 A 上点一下进入确认态、再点 B，会被当成「第二次确认」直接刷写。
    var cachedOtaConfirm by remember { mutableStateOf(false) }
    var localOtaConfirm by remember { mutableStateOf(false) }
    var credHint by remember { mutableStateOf("PIN ≥ 6 位，AP 密码 ≥ 8 位（仅锁车态生效）") }
    var showSourceEditor by remember { mutableStateOf(false) }

    // 1. 故障诊断明细（9 位掩码 + 传感器在线态）
    val activeFaults = CarProtocolConfig.decodeFaults(telemetry.faultMask)
    Text(
        "故障诊断 (mask=0x${telemetry.faultMask.toString(16).uppercase().padStart(4, '0')}) · IMU=${if (telemetry.imuOk) "OK" else "OFF"} · INA=${if (telemetry.inaOk) "OK" else "OFF"} · TEMP=${if (telemetry.tempOk) "OK" else "OFF"}",
        color = if (activeFaults.isEmpty()) palette.ok else palette.danger,
        fontSize = 10.sp,
        fontWeight = FontWeight.Bold
    )
    if (activeFaults.isEmpty()) {
        Text("无活跃故障", color = palette.textMuted, fontSize = 10.sp)
    } else {
        activeFaults.forEach { f ->
            Text("• $f", color = palette.danger, fontSize = 10.sp)
        }
    }
    telemetry.lastCmdError?.let { Text("指令错误: $it", color = palette.danger, fontSize = 10.sp) }
    telemetry.lastAckCmd?.let { Text("最近 ACK: $it", color = palette.ok, fontSize = 10.sp) }

    // 2. 锁车门禁与 IMU 校准 / 修改凭据
    Text(
        if (unlocked) "当前已锁车（Q1 断），校准、改密与固件 OTA 已放行" else "当前 ARMED 行驶态，请先锁车后再执行车端维护",
        color = if (unlocked) palette.ok else palette.danger,
        fontSize = 11.sp,
        fontWeight = FontWeight.Bold
    )

    if (unlocked) {
        DrawerChip("IMU 水平零偏校准 (gyro_cal)", false, palette, onClick = onGyroCal)

        Text("修改配对 PIN / AP 密码 (set_cred)", color = palette.textPrimary, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
        OutlinedTextField(
            value = newPin,
            onValueChange = { newPin = it },
            label = { Text("新配对 PIN (≥6位)", fontSize = 10.sp) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(
            value = newApPass,
            onValueChange = { newApPass = it },
            label = { Text("新热点密码 (≥8位)", fontSize = 10.sp) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        // [P1-6] 改密是不可逆的：提交后车端立即换 PIN/AP 密码，若输错就连不回车。
        // 原来点一下直接发，没有任何确认。改成两段式：第一次点变成"确认写入"红色按钮 + 提示文案，
        // 3 秒内不确认自动回退，避免误触把车锁死。
        DrawerChip(
            if (credConfirm) "⚠ 再点一次确认写入（PIN/AP 将立即变更）" else "提交新凭据",
            active = credConfirm,
            palette = palette,
            enabled = credConfirm || (newPin.length >= 6 && newApPass.length >= 8),
            onClick = {
                when {
                    newPin.length < 6 -> credHint = "错误：配对 PIN 至少 6 位"
                    newApPass.length < 8 -> credHint = "错误：AP 密码至少 8 位"
                    !credConfirm -> {
                        credConfirm = true
                        credHint = "确认后车端立即改用新 PIN / AP 密码，旧值作废。3 秒内再点一次提交。"
                    }
                    else -> {
                        credConfirm = false
                        onUpdateCredentials(newPin, newApPass)
                        credHint = "已发送 set_cred，请等待车端 ACK（随后请用新密码重连）"
                    }
                }
            }
        )
        LaunchedEffect(credConfirm) {
            if (credConfirm) {
                delay(3000)
                if (credConfirm) {
                    credConfirm = false
                    credHint = "已取消（超时未确认）。凭据未变更。"
                }
            }
        }
        Text(credHint, color = palette.textMuted, fontSize = 10.sp)
    }

    // 3. 远程更新与固件缓存（连车热点时自动尝试蜂窝通道，也可换外网 Wi-Fi）
    val hasLiveCarFw = telFresh && telemetry.fwCode > 0
    val hasNewApp = latestManifest != null && latestManifest.hasValidApk && latestManifest.appVersionCode > CarProtocolConfig.APP_VERSION_CODE
    val hasValidRemoteFw = latestManifest != null && latestManifest.hasValidFirmware
    val hasNewRemoteFw = hasValidRemoteFw && hasLiveCarFw && latestManifest!!.fwVersionCode > telemetry.fwCode
    val cachedUpToDate = cachedFirmware != null && hasLiveCarFw && cachedFirmware.fwVersionCode <= telemetry.fwCode

    Text(
        "远程更新与固件缓存（自动走外网/蜂窝通道）",
        color = palette.accent,
        fontSize = 11.sp,
        fontWeight = FontWeight.Bold
    )
    Text(
        if (hasLiveCarFw) {
            "App v${CarProtocolConfig.APP_VERSION_NAME} (code ${CarProtocolConfig.APP_VERSION_CODE}) · 车端 FW ${telemetry.fw} (code ${telemetry.fwCode}, minVer ${telemetry.minVer})"
        } else {
            "App v${CarProtocolConfig.APP_VERSION_NAME} (code ${CarProtocolConfig.APP_VERSION_CODE}) · 车端 FW 未连接（无法比对车端版本）"
        },
        color = palette.textPrimary,
        fontSize = 10.sp
    )
    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        DrawerChip("检查更新 (App+固件)", true, palette, onClick = onCheckAppUpdate)
        DrawerChip(if (useUpdateMirror) "镜像加速:开" else "镜像加速:关", useUpdateMirror, palette) {
            onToggleUpdateMirror(!useUpdateMirror)
        }
        DrawerChip("源地址", showSourceEditor, palette) { showSourceEditor = !showSourceEditor }
    }
    if (showSourceEditor) {
        OutlinedTextField(
            value = manifestUrl,
            onValueChange = onManifestUrlChange,
            label = { Text("清单 URL（GitHub HTTPS 或局域网 HTTP）", fontSize = 10.sp) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            DrawerChip("恢复默认 GitHub 源", false, palette) {
                onManifestUrlChange(AppUpdateManager.DEFAULT_MANIFEST_URL)
            }
        }
    }
    if (latestManifest != null) {
        val appLine = if (hasNewApp) {
            "App 有新版：v${latestManifest.appVersionName} (code ${latestManifest.appVersionCode})"
        } else {
            "清单已拉取，App 当前已是最新：v${latestManifest.appVersionName} (code ${latestManifest.appVersionCode})"
        }
        val fwLine = when {
            !hasValidRemoteFw -> "固件：清单未包含可刷固件（可跳过）"
            !hasLiveCarFw -> "固件：v${latestManifest.fwVersion} (code ${latestManifest.fwVersionCode}，未连车无法比对，可先缓存到手机)"
            hasNewRemoteFw -> "固件有新版：v${latestManifest.fwVersion} (code ${latestManifest.fwVersionCode} > 车端 ${telemetry.fwCode})"
            else -> "固件：v${latestManifest.fwVersion} (code ${latestManifest.fwVersionCode} ≤ 车端 ${telemetry.fwCode}，可跳过，无需强制刷)"
        }
        Text(appLine, color = if (hasNewApp) palette.ok else palette.textMuted, fontSize = 10.sp)
        Text(fwLine, color = if (hasNewRemoteFw) palette.ok else palette.textMuted, fontSize = 10.sp)
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        DrawerChip("下载并安装 APK", hasNewApp, palette, onClick = onInstallAppUpdate)
        DrawerChip("缓存固件到本地", hasValidRemoteFw, palette, onClick = onCacheFirmware)
    }
    // 3.4b 车热点无外网时的两条可执行出路（v2.3.0）
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        DrawerChip("打开网络设置", false, palette, onClick = onOpenNetworkSettings)
        DrawerChip("使用已缓存固件", cachedFirmware != null, palette, onClick = onUseCachedFirmware)
    }
    if (appUpdateProgressPct > 0) {
        LinearProgressIndicator(progress = { appUpdateProgressPct / 100f }, modifier = Modifier.fillMaxWidth())
    }
    Text(appUpdateStatusText, color = palette.textMuted, fontSize = 10.sp)

    // 3.5 已缓存固件优先刷写（连回 SoftAP 且锁车后可用）
    if (cachedFirmware != null) {
        Text(
            "已缓存固件：v${cachedFirmware.fwVersion} (code ${cachedFirmware.fwVersionCode}, ${cachedFirmware.fwSize / 1024}KB, sha=${cachedFirmware.fwSha256.take(10)}...)",
            color = palette.textPrimary,
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold
        )
        if (!hasLiveCarFw) {
            Text(
                "固件已在手机，请连回 SoftAP 锁车再刷",
                color = palette.accent,
                fontSize = 10.sp
            )
        } else if (cachedUpToDate) {
            Text(
                "提示：缓存固件 code(${cachedFirmware.fwVersionCode}) ≤ 车端当前(${telemetry.fwCode})，默认无需强制刷写，可跳过",
                color = palette.warn,
                fontSize = 10.sp
            )
        }
        // [P1-6] 刷固件同样不可逆（刷错版本、刷到一半断电都可能变砖），原来带条件的灰色按钮
        // 仍然可以点。这里 (a) 让"不可刷"的分支真正禁用，(b) 真正可刷时也要求二次确认。
        val cachedOtaReady = telFresh && unlocked && telemetry.otaKeyReady && !cachedUpToDate
        DrawerChip(
            when {
                !telFresh -> "刷写已缓存固件（请先连回 SoftAP）"
                !unlocked -> "当前 ARMED 行驶态，请先锁车再刷写"
                !telemetry.otaKeyReady -> "固件未配置 OTA 公钥，无法刷写"
                cachedUpToDate -> "缓存固件不高于车端，无需刷写"
                cachedOtaConfirm -> "⚠ 再点一次确认刷写（写入后不可回退）"
                else -> "刷写已缓存固件（优先）"
            },
            active = cachedOtaConfirm,
            palette = palette,
            enabled = cachedOtaReady,
            onClick = {
                if (!cachedOtaConfirm) {
                    cachedOtaConfirm = true
                } else {
                    cachedOtaConfirm = false
                    onStartCachedFirmwareOta()
                }
            }
        )
        LaunchedEffect(cachedOtaConfirm) {
            if (cachedOtaConfirm) {
                delay(5000)
                if (cachedOtaConfirm) cachedOtaConfirm = false
            }
        }
    } else {
        Text("本地缓存：暂无已缓存固件（可在外网点击「缓存固件到本地」）", color = palette.textMuted, fontSize = 10.sp)
    }

    // 4. 本地文件离线兜底 OTA（SoftAP 锁车门禁）
    // [P1-10] 原来把 "otaKey=true/false" 这种内部字段直接印在标题上，用户看不懂。
    Text(
        if (telemetry.otaKeyReady) "本地文件离线兜底 OTA" else "本地文件离线兜底 OTA · 固件未配置公钥",
        color = palette.textPrimary,
        fontSize = 11.sp,
        fontWeight = FontWeight.SemiBold
    )
    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        DrawerChip("选择固件 (.bin)", false, palette, onClick = onSelectFirmwareBin)
        DrawerChip("选择签名 (.json)", false, palette, onClick = onSelectFirmwareMeta)
    }
    // [P1-6] 三个"为什么不能刷"的分支原来只是换文案，chip 仍然可点（点了照样进刷写流程）。
    // 这里把同一份判定同时喂给 enabled，禁用时既没有点击回调也会播报禁用态。
    val otaReady = telFresh && unlocked && telemetry.otaKeyReady
    DrawerChip(
        when {
            !telFresh -> "开始刷写本地固件（请先连回 SoftAP）"
            !unlocked -> "当前 ARMED 行驶态，请先锁车再刷写"
            !telemetry.otaKeyReady -> "固件未配置 OTA 公钥，无法刷写"
            localOtaConfirm -> "⚠ 再点一次确认刷写本地固件（不可回退）"
            else -> "开始刷写本地固件"
        },
        active = localOtaConfirm,
        palette = palette,
        enabled = otaReady,
        onClick = {
            if (!localOtaConfirm) {
                localOtaConfirm = true
            } else {
                localOtaConfirm = false
                onStartFirmwareOta()
            }
        }
    )
    // [R2] 这个超时必须在 if (cachedFirmware != null) 之外，否则本地文件路径的确认态不会自动失效。
    LaunchedEffect(localOtaConfirm) {
        if (localOtaConfirm) {
            delay(5000)
            if (localOtaConfirm) localOtaConfirm = false
        }
    }
    if (otaProgressPct > 0) {
        LinearProgressIndicator(progress = { otaProgressPct / 100f }, modifier = Modifier.fillMaxWidth())
    }
    Text(otaStatusText, color = palette.textMuted, fontSize = 10.sp)
}

/**
 * 抽屉里唯一的按钮实现（全自绘，不依赖 M3 Button）。
 *
 * [P1-1] 触摸区：原 padding(8,5)+11sp ≈ 24dp 高、单字 chip 宽约 27dp，
 * 远低于 48dp 基线；抽屉是密集操作区，误触代价高（改密码、刷固件都在这里）。
 * 现统一抬到 MinTouchTarget，文字居中。
 *
 * [P1-6] 语义分离：原来 `active` 一个参数同时承担"选中"和"不可用"两种含义，
 * 且 clickable 永远生效 —— 于是"当前 ARMED 行驶态，请先锁车再刷写"这种看着是灰色的
 * 提示，点下去照样会执行。现在新增独立的 enabled，禁用时既不可点、也给出无障碍禁用态。
 */
/** [B-011] 抽屉小节标题：12sp / 半粗 / 主色 85%，与 10–11sp 说明文字拉开一档层级。 */
@Composable
private fun DrawerSectionTitle(text: String, palette: CockpitPalette) {
    Text(
        text,
        color = palette.textPrimary.copy(alpha = 0.85f),
        fontSize = 12.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.2.sp,
    )
}

@Composable
private fun DrawerChip(
    text: String,
    active: Boolean,
    palette: CockpitPalette,
    enabled: Boolean = true,
    minWidth: Dp? = null,
    onClick: () -> Unit
) {
    val shape = RoundedCornerShape(palette.cornerRadius)
    // T-003：选中态不再整块填 accent。实心香槟金会和「关键动作」抢注意力，
    // 8 个灯效 chip + 3 个 tab + 若干档位同时亮金会退化成旧版的亮黄铺满。
    // 改为：深底 + 1dp 香槟描边 + 香槟字，选中信息完整但只占一层薄边。
    val bg = when {
        !enabled -> palette.disabled.copy(alpha = 0.18f)
        active -> palette.accent.copy(alpha = 0.12f)
        else -> palette.chipIdleBg
    }
    val fg = when {
        !enabled -> palette.disabled
        active -> palette.accent
        else -> palette.textMuted
    }
    val border = if (active && enabled) {
        Modifier.border(1.dp, palette.accent, shape)
    } else {
        Modifier
    }
    Box(
        modifier = Modifier
            .heightIn(min = MinTouchTarget)
            .then(if (minWidth != null) Modifier.widthIn(min = minWidth) else Modifier)
            .clip(shape)
            .background(bg)
            .then(border)
            .then(
                if (enabled) Modifier
                    .clickable(role = Role.Button, onClick = onClick)
                    .semantics { role = Role.Button }
                else Modifier.semantics {
                    disabled()
                    role = Role.Button
                }
            )
            .padding(horizontal = 10.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            color = fg,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold
        )
    }
}

/**
 * [P1-7] 带本地回显 + 发送节流的 Slider。
 *
 * 原来的写法是 `Slider(value = x, onValueChange = { onSend(it.toInt()) })`：
 *  1) onValueChange 每一帧都触发，在 120Hz 面板上拖一次亮度会打出去上百个 cfg 包；
 *  2) 拖动过程中完全依赖父组件 state 回流刷新，网络一卡把手就"粘住"。
 * 这里拆成两条通道：拖动只更新本地的 local（保证跟手），真正下发按 60ms 节流，
 * 抬手（onValueChangeFinished）时再补发一次终值，确保最终态一定送到车上。
 */
@Composable
private fun ThrottledSlider(
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    enabled: Boolean = true,
    steps: Int = 0,
    onChange: (Float) -> Unit
) {
    var local by remember { mutableFloatStateOf(value) }
    var lastSentAt by remember { mutableLongStateOf(0L) }
    // [R4] 拖动中标记。节流丢弃的中间值不会写回父 state，一旦父回流就会把滑块拉回旧位置（回弹）。
    // 因此拖动期间忽略外部值，只在松手后允许同步。
    var dragging by remember { mutableStateOf(false) }
    // 车端回读/切 tab 时同步外部值；拖动中的本地值优先，否则会被回读打断
    LaunchedEffect(value, dragging) {
        if (!dragging) local = value
    }

    Slider(
        value = local,
        enabled = enabled,
        steps = steps,
        valueRange = valueRange,
        onValueChange = { v ->
            dragging = true
            local = v
            val now = System.currentTimeMillis()
            if (now - lastSentAt >= 60L) {
                lastSentAt = now
                onChange(v)
            }
        },
        onValueChangeFinished = {
            dragging = false
            onChange(local)
        }
    )
}

private fun parseHexColor(hex: String, fallback: Color): Color = runCatching {
    val clean = hex.removePrefix("#")
    val rgb = clean.toLong(16)
    Color((0xFF000000L or rgb).toInt())
}.getOrDefault(fallback)

/**
 * 抽屉左侧段轴（T-003 第 2 批）：120dp 固定宽、四段竖排。
 * 选中态 = accent 字 + 左侧 3×22dp 香槟短竖线 + accentSoft 底；
 * 未选中 = textMuted 字、透明底。每项 ≥48dp，标签横排不截断。
 */
@Composable
private fun DrawerSegmentRail(
    labels: List<Pair<String, String>>,
    selectedIndex: Int,
    palette: CockpitPalette,
    onSelect: (Int) -> Unit
) {
    val railShape = RoundedCornerShape(6.dp)
    Column(
        modifier = Modifier
            .width(120.dp)
            .fillMaxHeight()
            // [评审C] 横屏 360dp 高时 4 项刚好卡在边缘，300dp 分屏下第 3、4 项直接被裁且
            // 段轴自身不可滚。右侧内容卡早就有 verticalScroll，这里补齐。
            .verticalScroll(rememberScrollState())
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null
            ) {},
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        labels.forEachIndexed { idx, (title, sub) ->
            val on = idx == selectedIndex
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = MinTouchTarget)
                    .clip(railShape)
                    .background(if (on) palette.accentSoft else Color.Transparent)
                    .clickable(role = Role.Button) { onSelect(idx) }
                    .semantics {
                        role = Role.Tab
                        this.selected = on
                    },
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .padding(start = 4.dp)
                        .size(width = 3.dp, height = 22.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(if (on) palette.accent else Color.Transparent)
                )
                Column(
                    modifier = Modifier
                        .padding(start = 7.dp, end = 6.dp, top = 6.dp, bottom = 6.dp)
                        .weight(1f)
                ) {
                    Text(
                        title,
                        color = if (on) palette.accent else palette.textMuted,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        lineHeight = 15.sp
                    )
                    Text(
                        sub,
                        color = palette.textMuted,
                        fontSize = 9.sp,
                        lineHeight = 11.sp
                    )
                }
            }
        }
    }
}
