package com.esp32s3.car.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.esp32s3.car.protocol.CarProtocolConfig
import com.esp32s3.car.protocol.MatrixPresets
import com.esp32s3.car.protocol.SafetyState
import com.esp32s3.car.protocol.TelemetryState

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
    onLightChange: (mode: Int, bright: Int, colorHex: String, pattern: Int, speed: Int) -> Unit,
    onMatrixPreset: (String) -> Unit,
    onMatrixToggleCell: (Int, Int) -> Unit,
    onMatrixApplyCustom: (enable: Boolean, colorHex: String, rows: List<String>) -> Unit,
    onSelectPivot: (Int) -> Unit,
    onHornShort: () -> Unit,
    onHornLong: () -> Unit,
    onHornWarn: () -> Unit,
    onPlaySong: () -> Unit,
    onPlayBuzzerSeq: (List<Pair<Int, Int>>) -> Unit,
    onFanChange: (Int) -> Unit,
    onTsmChange: (Int) -> Unit,
    onTorqueChange: (Int) -> Unit,
    onHeadlessZero: () -> Unit,
    otaStatusText: String,
    otaProgressPct: Int,
    appUpdateStatusText: String,
    appUpdateProgressPct: Int,
    hasAvailableAppUpdate: Boolean,
    onGyroCal: () -> Unit,
    onUpdateCredentials: (newPin: String, newApPass: String) -> Unit,
    onSelectFirmwareBin: () -> Unit,
    onSelectFirmwareMeta: () -> Unit,
    onStartFirmwareOta: () -> Unit,
    onCheckAppUpdate: () -> Unit,
    onInstallAppUpdate: () -> Unit,
    onClose: () -> Unit
) {
    Column(
        modifier = modifier
            .background(palette.panelBg)
            .border(1.5.dp, palette.panelBorder)
            .padding(12.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                listOf("灯效/灯语", "外设/调校", "维护/OTA").forEachIndexed { i, title ->
                    DrawerChip(title, activeTab == i, palette) { onTabSelect(i) }
                }
            }
            Text(
                "×",
                color = palette.textPrimary,
                fontSize = 18.sp,
                modifier = Modifier.clickable(onClick = onClose).padding(4.dp)
            )
        }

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
                onSimLayerSelect = onSimLayerSelect,
                onLightChange = onLightChange,
                onMatrixPreset = onMatrixPreset,
                onMatrixToggleCell = onMatrixToggleCell,
                onMatrixApplyCustom = onMatrixApplyCustom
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
                hasAvailableAppUpdate = hasAvailableAppUpdate,
                onGyroCal = onGyroCal,
                onUpdateCredentials = onUpdateCredentials,
                onSelectFirmwareBin = onSelectFirmwareBin,
                onSelectFirmwareMeta = onSelectFirmwareMeta,
                onStartFirmwareOta = onStartFirmwareOta,
                onCheckAppUpdate = onCheckAppUpdate,
                onInstallAppUpdate = onInstallAppUpdate
            )
        }
    }
}

@Composable
private fun LightingDrawerTab(
    palette: CockpitPalette,
    simLayer: Int,
    lightMode: Int,
    lightBright: Int,
    customColorHex: String,
    customPattern: Int,
    customSpeed: Int,
    matrixRows: List<String>,
    matrixColorHex: String,
    matrixEnabled: Boolean,
    onSimLayerSelect: (Int) -> Unit,
    onLightChange: (Int, Int, String, Int, Int) -> Unit,
    onMatrixPreset: (String) -> Unit,
    onMatrixToggleCell: (Int, Int) -> Unit,
    onMatrixApplyCustom: (Boolean, String, List<String>) -> Unit
) {
    // 1. 状态模拟 L0-L7 + 三区点阵实时预览（1×16 前灯、2×16 底盘、4×18 尾灯）
    Text("车端状态模拟 (L0–L7) · 三区点阵预览", color = palette.textMuted, fontSize = 11.sp)
    val simLabels = listOf("L0行驶", "L1侧滑", "L2倒车", "L3转向", "L4软刹", "L5锁车", "L6低电", "L7故障")
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            simLabels.take(4).forEachIndexed { i, lbl ->
                DrawerChip(lbl, simLayer == i, palette) { onSimLayerSelect(i) }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            simLabels.drop(4).forEachIndexed { idx, lbl ->
                val i = idx + 4
                DrawerChip(lbl, simLayer == i, palette) { onSimLayerSelect(i) }
            }
        }
    }

    TriZoneLedPreview(
        palette = palette,
        simLayer = simLayer,
        matrixEnabled = matrixEnabled,
        matrixRows = matrixRows,
        matrixColorHex = matrixColorHex
    )

    // 2. 8 种基础灯效 (0..7) + 亮度 + 自定义参数
    Text("基础灯效 (0..7)", color = palette.textMuted, fontSize = 11.sp)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        CarProtocolConfig.LIGHT_MODE_NAMES.chunked(2).forEachIndexed { rowIdx, pair ->
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                pair.forEachIndexed { colIdx, label ->
                    val modeId = rowIdx * 2 + colIdx
                    DrawerChip(label, lightMode == modeId, palette) {
                        onLightChange(modeId, lightBright, customColorHex, customPattern, customSpeed)
                    }
                }
            }
        }
    }

    Text("亮度: $lightBright / 255", color = palette.textPrimary, fontSize = 11.sp)
    Slider(
        value = lightBright.toFloat(),
        onValueChange = { onLightChange(lightMode, it.toInt(), customColorHex, customPattern, customSpeed) },
        valueRange = 0f..255f
    )

    if (lightMode == 4) {
        Text("自定义灯效：颜色 / 图案(0..3) / 速度($customSpeed)", color = palette.textMuted, fontSize = 11.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            listOf("#00D4FF" to "青", "#FFD600" to "黄", "#FF3366" to "红", "#00FF88" to "绿", "#FFFFFF" to "白")
                .forEach { (hex, name) ->
                    DrawerChip(name, customColorHex.equals(hex, ignoreCase = true), palette) {
                        onLightChange(4, lightBright, hex, customPattern, customSpeed)
                    }
                }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            listOf("常亮", "呼吸", "流水", "彩虹").forEachIndexed { p, lbl ->
                DrawerChip(lbl, customPattern == p, palette) {
                    onLightChange(4, lightBright, customColorHex, p, customSpeed)
                }
            }
        }
        Slider(
            value = customSpeed.toFloat(),
            onValueChange = { onLightChange(4, lightBright, customColorHex, customPattern, it.toInt()) },
            valueRange = 1f..10f,
            steps = 8
        )
    }

    // 3. 尾灯 4×18 像素灯语（预设 + 可点击手绘画板）
    Text("尾灯 4×18 像素灯语（预设 + 点击格点手绘）", color = palette.textMuted, fontSize = 11.sp)
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        MatrixPresets.PRESETS.keys.forEach { sign ->
            DrawerChip(sign, false, palette) { onMatrixPreset(sign) }
        }
    }
    val matColor = parseHexColor(matrixColorHex, palette.accent)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(6.dp))
            .background(Color(0xFF090C12))
            .border(1.dp, palette.panelBorder, RoundedCornerShape(6.dp))
            .padding(6.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        for (r in 0 until MatrixPresets.ROWS) {
            val line = matrixRows.getOrElse(r) { "0".repeat(MatrixPresets.COLS) }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                for (c in 0 until MatrixPresets.COLS) {
                    val lit = line.getOrNull(c) == '1'
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .aspectRatio(1f)
                            .clip(RoundedCornerShape(2.dp))
                            .background(if (lit) matColor else Color(0xFF1D2430))
                            .clickable { onMatrixToggleCell(r, c) }
                    )
                }
            }
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        DrawerChip("下发手绘灯语", matrixEnabled, palette) {
            onMatrixApplyCustom(true, matrixColorHex, matrixRows)
        }
        DrawerChip("关闭灯语", !matrixEnabled, palette) {
            onMatrixApplyCustom(false, matrixColorHex, MatrixPresets.EMPTY)
        }
    }
}

@Composable
private fun TriZoneLedPreview(
    palette: CockpitPalette,
    simLayer: Int,
    matrixEnabled: Boolean,
    matrixRows: List<String>,
    matrixColorHex: String
) {
    val baseColor = when (simLayer) {
        7 -> palette.danger // L7 故障红闪
        5 -> palette.accent.copy(alpha = 0.55f) // L5 锁车态（抑制运动层，保留 L0/L0.5/L3）
        4 -> Color(0xFFFF1E2D) // L4 软刹红灯
        3 -> Color(0xFFFF8A00) // L3 转向琥珀
        2 -> Color(0xFFD2F0FF) // L2 倒车冷白
        1 -> Color(0xFFFF6E24) // L1 侧滑箭头橙红
        else -> palette.accent
    }
    val matColor = parseHexColor(matrixColorHex, Color(0xFFFFD600))
    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(74.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(Color(0xFF0A0D14))
            .border(1.dp, palette.panelBorder, RoundedCornerShape(6.dp))
            .padding(6.dp)
    ) {
        // 1×16 前灯条
        val frontStep = size.width / 16f
        for (i in 0 until 16) {
            val c = if (simLayer == 6 && (i < 2 || i >= 14)) palette.danger else baseColor
            drawRect(c, topLeft = Offset(i * frontStep + 1f, 2f), size = Size(frontStep - 2f, 6f))
        }
        // 2×16 左右底盘灯条
        for (i in 0 until 16) {
            drawRect(baseColor.copy(alpha = 0.65f), topLeft = Offset(i * frontStep + 1f, 14f), size = Size(frontStep - 2f, 4f))
            drawRect(baseColor.copy(alpha = 0.65f), topLeft = Offset(i * frontStep + 1f, 21f), size = Size(frontStep - 2f, 4f))
        }
        // 4×18 尾灯点阵
        val cellW = size.width / 18f
        val cellH = (size.height - 30f) / 4f
        for (r in 0 until 4) {
            val line = matrixRows.getOrElse(r) { "" }
            for (c in 0 until 18) {
                val cellCol = when {
                    simLayer == 7 -> palette.danger
                    simLayer == 3 && (c < 4 || c >= 14) -> Color(0xFFFF8A00)
                    simLayer == 4 -> Color(0xFFFF1E2D)
                    matrixEnabled && line.getOrNull(c) == '1' -> matColor
                    matrixEnabled -> Color(0xFF1A202B)
                    else -> baseColor.copy(alpha = 0.85f)
                }
                drawRect(
                    color = cellCol,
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
    onFanChange: (Int) -> Unit,
    onTsmChange: (Int) -> Unit,
    onTorqueChange: (Int) -> Unit,
    onHeadlessZero: () -> Unit
) {
    var customSeqText by remember { mutableStateOf("523:160,659:160,784:200,0:40,1047:300") }

    Text("喇叭与音乐（内置《春日影》+ 自定义音符）", color = palette.textMuted, fontSize = 11.sp)
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        DrawerChip("短鸣", false, palette, onHornShort)
        DrawerChip("长鸣", false, palette, onHornLong)
        DrawerChip("双鸣", false, palette, onHornWarn)
        DrawerChip("《春日影》", true, palette, onPlaySong)
    }
    OutlinedTextField(
        value = customSeqText,
        onValueChange = { customSeqText = it },
        label = { Text("自定义音符 (Hz:ms, 逗号分隔)", fontSize = 10.sp) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth()
    )
    DrawerChip("播放自定义音符序列 (buzzer_seq)", false, palette) {
        val parsed = customSeqText.split(",").mapNotNull { token ->
            val parts = token.trim().split(":")
            if (parts.size != 2) null
            else {
                val f = parts[0].trim().toIntOrNull()
                val ms = parts[1].trim().toIntOrNull()
                if (f != null && ms != null) f to ms else null
            }
        }
        if (parsed.isNotEmpty()) onPlayBuzzerSeq(parsed)
    }

    Text("散热风扇手动 PWM: $fanDuty%", color = palette.textPrimary, fontSize = 11.sp)
    Slider(value = fanDuty.toFloat(), onValueChange = { onFanChange(it.toInt()) }, valueRange = 0f..100f)

    Text(
        if (telemetry.imuOk) "TSM 陀螺仪稳向: $tsmGain%" else "TSM 陀螺仪稳向: IMU 离线已自动禁用",
        color = if (telemetry.imuOk) palette.textPrimary else palette.warn,
        fontSize = 11.sp
    )
    Slider(
        value = tsmGain.toFloat(),
        onValueChange = { onTsmChange(it.toInt()) },
        valueRange = 0f..100f,
        enabled = telemetry.imuOk
    )

    Text("前后扭矩分配: 前 $torqueFrontPct% : 后 ${100 - torqueFrontPct}%", color = palette.textPrimary, fontSize = 11.sp)
    Slider(value = torqueFrontPct.toFloat(), onValueChange = { onTorqueChange(it.toInt()) }, valueRange = 0f..100f)

    Text("麦轮旋转中心 (pivotCenter)", color = palette.textMuted, fontSize = 11.sp)
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        listOf("中心 (0)", "前轴 (1)", "后轴 (2)").forEachIndexed { idx, lbl ->
            DrawerChip(lbl, pivotCenter == idx, palette) { onSelectPivot(idx) }
        }
    }

    DrawerChip("无头航向一键回正 0° (headless_zero)", true, palette, onHeadlessZero)
}

@Composable
private fun MaintenanceDrawerTab(
    palette: CockpitPalette,
    telemetry: TelemetryState,
    otaStatusText: String,
    otaProgressPct: Int,
    appUpdateStatusText: String,
    appUpdateProgressPct: Int,
    hasAvailableAppUpdate: Boolean,
    onGyroCal: () -> Unit,
    onUpdateCredentials: (String, String) -> Unit,
    onSelectFirmwareBin: () -> Unit,
    onSelectFirmwareMeta: () -> Unit,
    onStartFirmwareOta: () -> Unit,
    onCheckAppUpdate: () -> Unit,
    onInstallAppUpdate: () -> Unit
) {
    val unlocked = telemetry.safetyState == SafetyState.LOCKED || telemetry.safetyState == SafetyState.FAULT_LATCHED
    var newPin by remember { mutableStateOf("") }
    var newApPass by remember { mutableStateOf("") }
    var credHint by remember { mutableStateOf("PIN ≥ 6 位，AP 密码 ≥ 8 位（仅锁车态生效）") }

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
        DrawerChip("IMU 水平零偏校准 (gyro_cal)", false, palette, onGyroCal)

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
        DrawerChip("提交新凭据", false, palette) {
            when {
                newPin.length < 6 -> credHint = "错误：配对 PIN 至少 6 位"
                newApPass.length < 8 -> credHint = "错误：AP 密码至少 8 位"
                else -> {
                    onUpdateCredentials(newPin, newApPass)
                    credHint = "已发送 set_cred，请等待车端 ACK"
                }
            }
        }
        Text(credHint, color = palette.textMuted, fontSize = 10.sp)
    }

    // 3. 小车固件无线 OTA（锁车门禁）
    Text(
        "小车固件 OTA · FW ${telemetry.fw} (minVer ${telemetry.minVer}) · otaKey=${telemetry.otaKeyReady}",
        color = palette.textPrimary,
        fontSize = 11.sp,
        fontWeight = FontWeight.SemiBold
    )
    if (unlocked) {
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            DrawerChip("选择固件 (.bin)", false, palette, onSelectFirmwareBin)
            DrawerChip("选择签名 (.json)", false, palette, onSelectFirmwareMeta)
        }
        DrawerChip(
            if (telemetry.otaKeyReady) "开始刷写小车固件 OTA" else "OTA_PUBKEY_NOT_CONFIGURED",
            telemetry.otaKeyReady,
            palette
        ) { if (telemetry.otaKeyReady) onStartFirmwareOta() }
    }
    if (otaProgressPct > 0) {
        LinearProgressIndicator(progress = { otaProgressPct / 100f }, modifier = Modifier.fillMaxWidth())
    }
    Text(otaStatusText, color = palette.textMuted, fontSize = 10.sp)

    // 4. App 自身更新（全时可用，不受锁车限制）
    Text(
        "App 更新 · 当前 v${CarProtocolConfig.APP_VERSION_NAME} (code ${CarProtocolConfig.APP_VERSION_CODE})",
        color = palette.textPrimary,
        fontSize = 11.sp,
        fontWeight = FontWeight.SemiBold
    )
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        DrawerChip("检查 App 更新", false, palette, onCheckAppUpdate)
        DrawerChip("下载并安装新版 APK", hasAvailableAppUpdate, palette, onInstallAppUpdate)
    }
    if (appUpdateProgressPct > 0) {
        LinearProgressIndicator(progress = { appUpdateProgressPct / 100f }, modifier = Modifier.fillMaxWidth())
    }
    Text(appUpdateStatusText, color = palette.textMuted, fontSize = 10.sp)
}

@Composable
private fun DrawerChip(text: String, active: Boolean, palette: CockpitPalette, onClick: () -> Unit) {
    val shape = RoundedCornerShape(palette.cornerRadius)
    Box(
        modifier = Modifier
            .clip(shape)
            .background(if (active) palette.accent else Color(0x14FFFFFF))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 5.dp)
    ) {
        Text(
            text = text,
            color = if (active) Color(0xFF0A0D12) else palette.textMuted,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold
        )
    }
}

private fun parseHexColor(hex: String, fallback: Color): Color = runCatching {
    val clean = hex.removePrefix("#")
    val rgb = clean.toLong(16)
    Color((0xFF000000L or rgb).toInt())
}.getOrDefault(fallback)
