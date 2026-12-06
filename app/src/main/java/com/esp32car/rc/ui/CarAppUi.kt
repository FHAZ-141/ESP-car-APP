package com.esp32car.rc.ui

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
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.esp32car.rc.model.FaultMask
import com.esp32car.rc.model.SafetyState
import com.esp32car.rc.ui.spatial.SpatialActionButton
import com.esp32car.rc.ui.spatial.SpatialArcGauge
import com.esp32car.rc.ui.spatial.SpatialCenterStage
import com.esp32car.rc.ui.spatial.SpatialCockpitBackdrop
import com.esp32car.rc.ui.spatial.SpatialControlPanel
import com.esp32car.rc.ui.spatial.SpatialGlassSurface
import com.esp32car.rc.ui.spatial.SpatialPowerSensorCard
import com.esp32car.rc.ui.spatial.SpatialPrecisionJoystick
import com.esp32car.rc.ui.spatial.SpatialSelectablePill
import com.esp32car.rc.ui.spatial.SpatialSessionBusyDialog
import com.esp32car.rc.ui.spatial.SpatialStatusChip
import com.esp32car.rc.ui.theme.LocalSpatialPalette
import com.esp32car.rc.ui.theme.SpatialGlassTheme
import com.esp32car.rc.ui.theme.SpatialTypography
import com.esp32car.rc.vm.CarViewModel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/**
 * 四态窗口分级（兼顾 realme GT6 手机横/竖屏与一加平板 2 Pro 7:5 大屏横/竖屏）。
 */
private enum class SpatialFormFactor {
    PHONE_LANDSCAPE,
    PHONE_PORTRAIT,
    TABLET_LANDSCAPE,
    TABLET_PORTRAIT
}

/**
 * Spatial Glass Cockpit v2.0 独立重构主入口（保持 CarAppRoot 签名供 MainActivity 调用）。
 *
 * 性能契约：
 * - 根节点仅订阅 driveConfig.profile 布尔量驱动双主题切换；
 * - 10Hz 遥测与 50Hz 摇杆输入被严格隔离在叶子 Composable 内，绝不触发整树重组。
 */
@Composable
fun CarAppRoot(vm: CarViewModel) {
    val isDrift by remember(vm) {
        vm.driveConfig.map { it.profile == 1 }.distinctUntilChanged()
    }.collectAsState(initial = false)

    SpatialGlassTheme(isDrift = isDrift) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val formFactor = remember(maxWidth, maxHeight) {
                when {
                    maxWidth >= 820.dp && maxHeight >= 540.dp -> SpatialFormFactor.TABLET_LANDSCAPE
                    maxWidth >= 580.dp && maxHeight > maxWidth -> SpatialFormFactor.TABLET_PORTRAIT
                    maxWidth >= maxHeight -> SpatialFormFactor.PHONE_LANDSCAPE
                    else -> SpatialFormFactor.PHONE_PORTRAIT
                }
            }
            var activeDockTab by remember { mutableIntStateOf(0) } // 0=驾驶, 1=灯效风扇, 2=标定诊断, 3=OTA

            // 底层 AGSL / Canvas 动态光影空间背景
            SpatialCockpitBackdrop(isDrift = isDrift, modifier = Modifier.fillMaxSize())

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .windowInsetsPadding(WindowInsets.safeDrawing)
                    .padding(horizontal = if (formFactor == SpatialFormFactor.PHONE_LANDSCAPE) 8.dp else 12.dp, vertical = 6.dp)
            ) {
                when (formFactor) {
                    SpatialFormFactor.TABLET_LANDSCAPE -> TabletLandscapeCockpit(
                        vm = vm,
                        isDrift = isDrift,
                        activeDockTab = activeDockTab,
                        onDockTab = { activeDockTab = it }
                    )
                    SpatialFormFactor.PHONE_LANDSCAPE -> PhoneLandscapeCockpit(
                        vm = vm,
                        isDrift = isDrift,
                        activeDockTab = activeDockTab,
                        onDockTab = { activeDockTab = it }
                    )
                    SpatialFormFactor.TABLET_PORTRAIT,
                    SpatialFormFactor.PHONE_PORTRAIT -> PortraitCockpit(
                        vm = vm,
                        isDrift = isDrift,
                        isTablet = formFactor == SpatialFormFactor.TABLET_PORTRAIT,
                        activeDockTab = activeDockTab,
                        onDockTab = { activeDockTab = it }
                    )
                }

                SpatialSessionBusyDialog(vm = vm)
            }
        }
    }
}

// ============================================================================
// 1. 一加平板 2 Pro (7:5 横屏) —— 68% 空间座舱 + 32% 右侧常驻/可展开 Split-Pane 指挥舱
// ============================================================================
@Composable
private fun TabletLandscapeCockpit(
    vm: CarViewModel,
    isDrift: Boolean,
    activeDockTab: Int,
    onDockTab: (Int) -> Unit
) {
    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        SpatialTopInstrumentBar(vm = vm, isDrift = isDrift, compact = false)

        Row(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // 左侧主操控空间（展开右侧分栏时自适应收缩为 68%，不遮挡主舞台与急停）
            Column(
                modifier = Modifier
                    .weight(if (activeDockTab > 0) 0.66f else 1f)
                    .fillMaxHeight(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // 左翼：动力/传感器常驻卡 + 左精密摇杆
                    Column(
                        modifier = Modifier
                            .weight(0.32f)
                            .fillMaxHeight(),
                        verticalArrangement = Arrangement.SpaceBetween,
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        TelemetryCardHost(vm = vm, compact = false, modifier = Modifier.fillMaxWidth())
                        LeftJoystickCluster(vm = vm, isDrift = isDrift, stickSize = 152.dp)
                    }

                    // 中央 3D 轨道 / 72 刻度滑移角大舞台
                    SpatialGlassSurface(
                        modifier = Modifier
                            .weight(0.36f)
                            .fillMaxHeight(),
                        cornerRadius = 22.dp
                    ) {
                        StageHost(vm = vm, isDrift = isDrift, compact = false)
                    }

                    // 右翼：模式快捷控制 + 右精密摇杆
                    Column(
                        modifier = Modifier
                            .weight(0.32f)
                            .fillMaxHeight(),
                        verticalArrangement = Arrangement.SpaceBetween,
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        ModeQuickControlCard(vm = vm, isDrift = isDrift, compact = false)
                        RightJoystickCluster(vm = vm, isDrift = isDrift, stickSize = 152.dp)
                    }
                }

                SpatialBottomDock(
                    vm = vm,
                    isDrift = isDrift,
                    activeTab = activeDockTab,
                    onTabChange = onDockTab,
                    compact = false
                )
            }

            // 右侧 Split-Pane 空间指挥舱（点击 Tab 1/2/3 时在右侧平滑展开）
            if (activeDockTab > 0) {
                SpatialControlPanel(
                    vm = vm,
                    tab = activeDockTab - 1,
                    onTabChange = { onDockTab(it + 1) },
                    onClose = { onDockTab(0) },
                    isSplitPane = true,
                    modifier = Modifier
                        .weight(0.34f)
                        .fillMaxHeight()
                )
            }
        }
    }
}

// ============================================================================
// 2. realme GT6 手机横屏 —— 紧凑三翼沉浸座舱 + 居中悬浮玻璃抽屉（永不遮挡急停/解锁）
// ============================================================================
@Composable
private fun PhoneLandscapeCockpit(
    vm: CarViewModel,
    isDrift: Boolean,
    activeDockTab: Int,
    onDockTab: (Int) -> Unit
) {
    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        SpatialTopInstrumentBar(vm = vm, isDrift = isDrift, compact = true)

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
        ) {
            Row(
                modifier = Modifier.fillMaxSize(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // 左翼
                Column(
                    modifier = Modifier
                        .weight(0.31f)
                        .fillMaxHeight(),
                    verticalArrangement = Arrangement.SpaceBetween,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    TelemetryCardHost(vm = vm, compact = true, modifier = Modifier.fillMaxWidth())
                    LeftJoystickCluster(vm = vm, isDrift = isDrift, stickSize = 118.dp)
                }

                // 中央舞台
                SpatialGlassSurface(
                    modifier = Modifier
                        .weight(0.38f)
                        .fillMaxHeight(),
                    cornerRadius = 18.dp
                ) {
                    StageHost(vm = vm, isDrift = isDrift, compact = true)
                }

                // 右翼
                Column(
                    modifier = Modifier
                        .weight(0.31f)
                        .fillMaxHeight(),
                    verticalArrangement = Arrangement.SpaceBetween,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    ModeQuickControlCard(vm = vm, isDrift = isDrift, compact = true)
                    RightJoystickCluster(vm = vm, isDrift = isDrift, stickSize = 118.dp)
                }
            }

            // 手机横屏悬浮玻璃抽屉：锚定于顶栏下方，永不遮挡顶部急停与解锁 Q1
            if (activeDockTab > 0) {
                SpatialControlPanel(
                    vm = vm,
                    tab = activeDockTab - 1,
                    onTabChange = { onDockTab(it + 1) },
                    onClose = { onDockTab(0) },
                    isSplitPane = false,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .fillMaxWidth(0.76f)
                        .fillMaxHeight(0.96f)
                )
            }
        }

        SpatialBottomDock(
            vm = vm,
            isDrift = isDrift,
            activeTab = activeDockTab,
            onTabChange = onDockTab,
            compact = true
        )
    }
}

// ============================================================================
// 3. 竖屏自适应（手机竖屏 / 平板 5:7 竖屏）—— 上方仪表主舞台 + 下方双摇杆防遮挡
// ============================================================================
@Composable
private fun PortraitCockpit(
    vm: CarViewModel,
    isDrift: Boolean,
    isTablet: Boolean,
    activeDockTab: Int,
    onDockTab: (Int) -> Unit
) {
    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        SpatialTopInstrumentBar(vm = vm, isDrift = isDrift, compact = !isTablet)

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                TelemetryCardHost(vm = vm, compact = !isTablet, modifier = Modifier.fillMaxWidth())

                // 上移的主舞台，确保下半区摇杆不被遮挡
                SpatialGlassSurface(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    cornerRadius = 20.dp
                ) {
                    StageHost(vm = vm, isDrift = isDrift, compact = !isTablet)
                }

                ModeQuickControlCard(vm = vm, isDrift = isDrift, compact = true)

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val stickDp = if (isTablet) 168.dp else 132.dp
                    LeftJoystickCluster(vm = vm, isDrift = isDrift, stickSize = stickDp)
                    RightJoystickCluster(vm = vm, isDrift = isDrift, stickSize = stickDp)
                }
            }

            if (activeDockTab > 0) {
                SpatialControlPanel(
                    vm = vm,
                    tab = activeDockTab - 1,
                    onTabChange = { onDockTab(it + 1) },
                    onClose = { onDockTab(0) },
                    isSplitPane = false,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .fillMaxHeight(0.72f)
                )
            }
        }

        SpatialBottomDock(
            vm = vm,
            isDrift = isDrift,
            activeTab = activeDockTab,
            onTabChange = onDockTab,
            compact = !isTablet
        )
    }
}

// ============================================================================
// 顶部三段式仪表集群（Top Instrument Bar）：安全状态 + 模式切换 + TSM 环 + 解锁 Q1 / 急停
// ============================================================================
@Composable
private fun SpatialTopInstrumentBar(
    vm: CarViewModel,
    isDrift: Boolean,
    compact: Boolean
) {
    val palette = LocalSpatialPalette.current
    val tel by vm.telemetry.collectAsState()
    val drive by vm.driveConfig.collectAsState()
    val cfg by vm.configOta.collectAsState()

    val badgeColor = when (tel.state) {
        SafetyState.ARMED -> palette.armedGreen
        SafetyState.FAULT_LATCHED -> palette.dangerRed
        SafetyState.SOFT_BRAKE, SafetyState.LOCKED -> palette.warningAmber
    }
    val faultSummary = remember(tel.faultMask) {
        val filtered = tel.faultMask and FaultMask.BIT6.inv()
        val decoded = FaultMask.decode(filtered)
        if (decoded.isEmpty()) {
            "故障锁存 · Q1 断"
        } else {
            val shortNames = decoded.take(2).map { raw ->
                when {
                    raw.contains("急停") -> "急停锁存"
                    raw.contains("UDP") -> "通信超时"
                    raw.contains("翻车") -> "翻滚保护"
                    raw.contains("低压") -> "电池低压"
                    raw.contains("饱和") -> "电流饱和"
                    raw.contains("GY-521") -> "陀螺仪离线"
                    raw.contains("INA226") -> "INA226离线"
                    raw.contains("租约") -> "断控锁车"
                    else -> raw
                }
            }
            shortNames.joinToString(" / ") + " · Q1 断"
        }
    }
    val badgeText = when {
        !tel.connected -> "未连接 · ${cfg.activeProfile.carIp}"
        tel.state == SafetyState.ARMED -> "ARMED · 50Hz HMAC"
        tel.state == SafetyState.FAULT_LATCHED -> faultSummary
        tel.state == SafetyState.SOFT_BRAKE -> "SOFT BRAKE · 软刹"
        else -> "DISARMED · 待解锁"
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        SpatialGlassSurface(
            modifier = Modifier.fillMaxWidth(),
            elevated = true,
            cornerRadius = if (compact) 14.dp else 18.dp
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = if (compact) 8.dp else 14.dp, vertical = if (compact) 5.dp else 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                // 左侧：安全徽章 + 方案 A 并发路由状态
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    SpatialStatusChip(
                        label = badgeText,
                        dotColor = badgeColor,
                        highlightBorder = true
                    )
                    if (!compact) {
                        SpatialStatusChip(
                            label = if (cfg.carNetworkBound) "Wi-Fi直连 + 5G并发" else "等待车端热点",
                            dotColor = if (cfg.carNetworkBound) palette.primaryAccent else palette.textMuted
                        )
                    }
                }

                // 中部：穹光全向 / 夜雨漂移 双主题模式胶囊（运行中自动由 ViewModel 拦截）
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(Color.Black.copy(alpha = 0.28f))
                        .border(1.dp, palette.glassBorder, RoundedCornerShape(999.dp))
                        .padding(2.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    SpatialSelectablePill(
                        text = if (compact) "穹光全向" else "穹光 · 全向",
                        selected = !isDrift,
                        onClick = { vm.setTireProfile(0) }
                    )
                    SpatialSelectablePill(
                        text = if (compact) "夜雨漂移" else "夜雨 · 漂移",
                        selected = isDrift,
                        onClick = { vm.setTireProfile(1) }
                    )
                }

                // 右侧：TSM 增益环 + 解锁 Q1 + 红色急停（最高安全优先级，常驻不可遮挡）
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.End
                ) {
                    if (!compact) {
                        SpatialArcGauge(
                            valueText = "${drive.tsmGain}%",
                            unitLabel = "TSM",
                            progress = drive.tsmGain / 100f,
                            size = 46.dp
                        )
                        Spacer(Modifier.width(8.dp))
                    }
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .background(palette.armedGreen.copy(alpha = 0.20f))
                            .border(1.dp, palette.armedGreen.copy(alpha = 0.80f), RoundedCornerShape(12.dp))
                            .clickable { vm.requestUnlock() }
                            .padding(horizontal = if (compact) 10.dp else 14.dp, vertical = if (compact) 6.dp else 9.dp)
                    ) {
                        Text(
                            text = "解锁 Q1",
                            style = SpatialTypography.pillTitle.copy(color = palette.armedGreen, fontWeight = FontWeight.Bold)
                        )
                    }
                    Spacer(Modifier.width(6.dp))
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .background(
                                Brush.horizontalGradient(listOf(palette.estopFill, palette.estopGlow))
                            )
                            .border(1.dp, Color.White.copy(alpha = 0.35f), RoundedCornerShape(12.dp))
                            .clickable { vm.triggerEstop() }
                            .padding(horizontal = if (compact) 12.dp else 16.dp, vertical = if (compact) 6.dp else 9.dp)
                    ) {
                        Text(
                            text = "急停",
                            style = SpatialTypography.pillTitle.copy(color = Color.White, fontWeight = FontWeight.ExtraBold)
                        )
                    }
                }
            }
        }

        // 实时连接状态与报错提示条（statusBanner 显式渲染，便于真机排查连不上/断控/路由原因）
        if (cfg.statusBanner.isNotBlank()) {
            val isAlert = cfg.statusBanner.contains("失败") ||
                cfg.statusBanner.contains("断开") ||
                cfg.statusBanner.contains("未识别") ||
                cfg.statusBanner.contains("死手") ||
                cfg.statusBanner.contains("撤销") ||
                cfg.statusBanner.contains("拒绝")
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(
                        if (isAlert) palette.dangerRed.copy(alpha = 0.16f)
                        else Color.Black.copy(alpha = 0.26f)
                    )
                    .border(
                        width = 1.dp,
                        color = if (isAlert) palette.dangerRed.copy(alpha = 0.55f) else palette.glassBorder,
                        shape = RoundedCornerShape(10.dp)
                    )
                    .padding(horizontal = 10.dp, vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = cfg.statusBanner,
                    style = SpatialTypography.telemetryCompact.copy(
                        fontSize = 11.sp,
                        color = if (isAlert) palette.warningAmber else palette.textSecondary
                    ),
                    maxLines = 1
                )
            }
        }
    }
}

// ============================================================================
// 叶子遥测/舞台/摇杆/快捷控制/底部 Dock 组件（严格隔离订阅域）
// ============================================================================
@Composable
private fun TelemetryCardHost(vm: CarViewModel, compact: Boolean, modifier: Modifier = Modifier) {
    val tel by vm.telemetry.collectAsState()
    val history by vm.currentHistory.collectAsState()
    SpatialPowerSensorCard(
        telemetry = tel,
        currentHistory = history,
        compact = compact,
        modifier = modifier
    )
}

@Composable
private fun StageHost(vm: CarViewModel, isDrift: Boolean, compact: Boolean) {
    val tel by vm.telemetry.collectAsState()
    SpatialCenterStage(
        isDrift = isDrift,
        telemetry = tel,
        compact = compact,
        modifier = Modifier.fillMaxSize()
    )
}

@Composable
private fun LeftJoystickCluster(vm: CarViewModel, isDrift: Boolean, stickSize: Dp) {
    SpatialPrecisionJoystick(
        title = if (isDrift) "STEERING" else "OMNI TRANSLATE",
        subtitle = if (isDrift) "精准转向" else "前后油门 · 左右横移",
        size = stickSize,
        onMove = { x, y -> vm.submitTouchLeft(x, y) }
    )
}

@Composable
private fun RightJoystickCluster(vm: CarViewModel, isDrift: Boolean, stickSize: Dp) {
    SpatialPrecisionJoystick(
        title = if (isDrift) "THROTTLE / BRAKE" else "YAW ROTATE",
        subtitle = if (isDrift) "油门 · 线性制动" else "原地自旋转向",
        size = stickSize,
        onMove = { x, y -> vm.submitTouchRight(x, y) }
    )
}

@Composable
private fun ModeQuickControlCard(
    vm: CarViewModel,
    isDrift: Boolean,
    compact: Boolean
) {
    val palette = LocalSpatialPalette.current
    val drive by vm.driveConfig.collectAsState()

    SpatialGlassSurface(
        modifier = Modifier.fillMaxWidth(),
        cornerRadius = if (compact) 14.dp else 18.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = if (compact) 6.dp else 8.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (!isDrift) {
                val pivotLabel = when (drive.pivotCenter) {
                    1 -> "圆心:车头"
                    2 -> "圆心:车尾"
                    else -> "圆心:中心"
                }
                SpatialSelectablePill(
                    text = pivotLabel,
                    selected = drive.pivotCenter != 0,
                    onClick = { vm.cyclePivotCenter() },
                    modifier = Modifier.weight(1f)
                )
                SpatialSelectablePill(
                    text = if (drive.headless) "无头:开" else "无头:关",
                    selected = drive.headless,
                    onClick = { vm.updateDrive { it.copy(headless = !it.headless) } },
                    modifier = Modifier.weight(1f)
                )
            } else {
                SpatialActionButton(
                    text = "手刹",
                    accent = palette.primaryAccent,
                    onClick = { vm.triggerHandbrakePulse() },
                    modifier = Modifier.weight(0.9f)
                )
                SpatialSelectablePill(
                    text = "正常差速",
                    selected = drive.mode == 2,
                    onClick = { vm.setDriveMode(2) },
                    modifier = Modifier.weight(1f)
                )
                SpatialSelectablePill(
                    text = "漂移甩尾",
                    selected = drive.mode == 3,
                    onClick = { vm.setDriveMode(3) },
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun SpatialBottomDock(
    vm: CarViewModel,
    isDrift: Boolean,
    activeTab: Int,
    onTabChange: (Int) -> Unit,
    compact: Boolean
) {
    val palette = LocalSpatialPalette.current
    val drive by vm.driveConfig.collectAsState()
    val tabs = listOf("驾驶", "灯效·风扇", "标定", "OTA")

    SpatialGlassSurface(
        modifier = Modifier.fillMaxWidth(),
        elevated = true,
        cornerRadius = if (compact) 14.dp else 18.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 10.dp, vertical = if (compact) 5.dp else 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // G1..G4 漂移/速度档位胶囊
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                (1..4).forEach { g ->
                    SpatialSelectablePill(
                        text = "G$g",
                        selected = drive.gear == g,
                        onClick = { vm.setGear(g) }
                    )
                }
            }

            Spacer(Modifier.width(4.dp))

            // 快捷喇叭 & 动作宏
            SpatialActionButton(
                text = "🔊 喇叭",
                accent = palette.primaryAccent,
                onClick = { vm.playHorn() }
            )
            SpatialActionButton(
                text = if (isDrift) "甩尾入弯" else "360°旋",
                accent = palette.secondaryAccent,
                onClick = { vm.triggerMacro(1) }
            )
            SpatialActionButton(
                text = if (isDrift) "180° J-Turn" else "蟹行闪避",
                accent = palette.secondaryAccent,
                onClick = { vm.triggerMacro(2) }
            )

            Spacer(Modifier.width(6.dp))

            // 4 大页面 / 悬浮抽屉（平板为右侧 Split-Pane）
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                tabs.forEachIndexed { idx, label ->
                    SpatialSelectablePill(
                        text = label,
                        selected = activeTab == idx,
                        onClick = { onTabChange(if (activeTab == idx && idx > 0) 0 else idx) }
                    )
                }
            }
        }
    }
}
