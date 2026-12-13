package com.esp32s3.car.ui

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * T-001「每个灯效的独立配色面板」的纯逻辑层。
 *
 * 为什么单独一个文件：面板里真正会出错的不是 Composable，而是
 * 「车端回读的 [bg, primary, secondary] 顺序 ↔ App 展示的 [主, 辅, 底] 顺序」、
 * 「色板取色相 + 滑条调饱和/明度」这套换算，以及「改一行 → 预览 → 保存 → 恢复默认」
 * 的状态迁移。这些全部做成无 Android 依赖的纯函数，JVM 单测可以直接跑
 * （`app/src/test/java/com/esp32s3/car/ui/LightPaletteEditorTest.kt`）。
 *
 * 硬约束（来自 开发规范.md）：
 * - 本文件**不得** import android.* / androidx.*，否则 JVM 单测会因 android.jar 桩抛错。
 * - 颜色真源：固件 `esp32s3_car_fw/src/lighting_engine.cpp` 的 `kFactoryModePalettes`
 *   （顺序就是 [bg, primary, secondary]），App 侧镜像成 [FactoryModePalettes]。
 *   改固件出厂色时这里必须同步，否则「恢复默认」会展示一套、车端跑另一套。
 */

/** 协议里没有这些值时的兜底色，与固件 `LightModePalette{}` 的空值观感对齐。 */
const val PaletteFallbackHex = "#000000"

/** 面板里「改一个颜色」的对象：与 `set_light_pal` 的三个字段一一对应。 */
enum class PaletteSlot(val wireKey: String, val label: String, val shortLabel: String) {
    BACKGROUND("bg", "背景底色", "背景"),
    PRIMARY("primary", "主色", "主色"),
    SECONDARY("secondary", "副色", "副色");

    companion object {
        /** 面板里自上而下的固定顺序：背景 → 主色 → 副色（与固件 kFactoryModePalettes 同序）。 */
        val ordered: List<PaletteSlot> = listOf(BACKGROUND, PRIMARY, SECONDARY)
    }
}

/**
 * 预设色板：16 个常用色（T-001 要求 12–16）。
 *
 * 前 10 个是 T-003 定稿顺序，用户肌肉记忆已形成，**不要重排**；
 * 后 6 个是 T-001 补的：香槟金（主题色）、琥珀、亮绿、玫红、紫、近黑，
 * 专门给「背景底色」挑暗色用——原来 10 色里没有可用的暗底，用户只能选纯黑。
 *
 * 放在纯逻辑文件里而不是 CockpitTheme.kt，是为了让 JVM 单测能直接引用：
 * CockpitTheme.kt 里同文件的 `LightSwatches` 会碰 `android.graphics.Color`，
 * 单测一旦触发那个文件的类初始化就会抛 "not mocked"。
 */
val PaletteSwatchHexes: List<String> = listOf(
    "#00D4FF", "#0066FF", "#22C8FF", "#00DC78", "#FF4600",
    "#FF0008", "#EC00B2", "#9A5CFF", "#FFD600", "#FFFFFF",
    "#C4A574", "#FF8A00", "#00E676", "#FF3366", "#7C4DFF", "#0A0A0A"
)

/**
 * 固件 12 套灯效的出厂三色，**顺序 [bg, primary, secondary]**。
 * 真源：`lighting_engine.cpp` 的 `kFactoryModePalettes[LIGHT_MODE_COUNT]`。
 */
val FactoryModePalettes: Map<Int, List<String>> = mapOf(
    0 to listOf("#000E26", "#1E84BE", "#BAECFF"),
    1 to listOf("#00182C", "#00D0E2", "#EC00B2"),
    2 to listOf("#38004A", "#A81200", "#FF9618"),
    3 to listOf("#000000", "#FF0008", "#001CFF"),
    4 to listOf("#000000", "#00D4FF", "#000000"),
    5 to listOf("#080E22", "#00E4FF", "#EB00AF"),
    6 to listOf("#000000", "#22C8FF", "#9A5CFF"),
    7 to listOf("#060C12", "#00DC78", "#FF4600"),
    8 to listOf("#120C04", "#E6A83A", "#FFF2CC"),
    9 to listOf("#021008", "#00E676", "#B8FFE0"),
    10 to listOf("#140A00", "#FF9E00", "#FFF0B3"),
    11 to listOf("#081018", "#9EFF00", "#00E5FF")
)

/** 灯效总数（固件 LIGHT_MODE_COUNT），面板与测试都用它兜底。 */
val FactoryModeCount: Int = FactoryModePalettes.size

/**
 * 每套灯效「怎么运动 + 怎么对应车辆状态」的只读说明。
 *
 * 真源是固件各 `renderXxxUpgraded()` 的实现与注释（lighting_engine.cpp 里每个 mode 一节）。
 * 这一段**只读**：用户能改颜色，但不能改运动方式与状态映射，所以没有对应的下发通道。
 */
val LightModeMotionMap: Map<Int, String> = mapOf(
    0 to "街车/漂移两套呼吸曲线；车速越快呼吸越快，三色分层固定不混色。",
    1 to "三色沿灯带流动；轮速决定流速，倒退时反向。",
    2 to "严格三色防泛白；车速与侧滑抬高热核亮度。",
    3 to "底色铺间隙底光；轮速加快追击节拍，过弯外侧底盘增亮。",
    4 to "单色主色 + 可选三色板；车速给一点亮度加成。",
    5 to "底色铺满底场，主色扫描框，副色作波峰内芯；转向时整体偏斜。",
    6 to "三色平滑插值成波；车速与侧滑改变波长与亮度。",
    7 to "三色全接管；静止怠速可预览，轮速/横摆/侧滑实时可视化。",
    8 to "麦轮规整 vs 漂移边缘增强两套轮廓；轮速滚动、左右差速，侧滑/横摆驱动重心横移。",
    9 to "轮速加快雨落并拉长底盘反光流线；横摆让尾部雨丝微倾。",
    10 to "轮速加速扫频，底盘切为向后地面流线（倒退反向）；横摆让前脸扫描中心偏向弯心。",
    11 to "横摆/侧滑驱动左右底盘荷载转移与前后光翼横移；轮速给纵向涌动。"
)

/** 只读映射文案；未知模式给一句明确兜底，不留空行。 */
fun lightMotionSummaryFor(mode: Int): String =
    LightModeMotionMap[mode] ?: "该灯效编号超出 0..11，车端没有对应的运动/状态映射。"

/** 该模式的出厂三色，顺序 [bg, primary, secondary]。 */
fun factoryPaletteFor(mode: Int): List<String> =
    FactoryModePalettes[mode] ?: listOf(PaletteFallbackHex, "#00D4FF", PaletteFallbackHex)

/**
 * 是不是合法的 #RRGGBB（大小写不敏感，# 可省）。
 *
 * 逐字符校验而不是 `toLongOrNull(16)`：后者会接受 `"-12345"` 这种带符号的 6 字符输入，
 * 解析出负数后在移位取通道时得到垃圾色，最后被当作合法色下发到车端。
 */
fun isValidHex(raw: String?): Boolean {
    val s = raw?.trim()?.removePrefix("#") ?: return false
    if (s.length != 6) return false
    return s.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }
}

/** 统一成 `#RRGGBB` 大写；非法输入回落 [PaletteFallbackHex]（绝不下发非法 hex）。 */
fun normalizeHex(raw: String?): String {
    if (!isValidHex(raw)) return PaletteFallbackHex
    val v = raw!!.trim().removePrefix("#").toLong(16)
    return rgbToHex(((v shr 16) and 0xFF).toInt(), ((v shr 8) and 0xFF).toInt(), (v and 0xFF).toInt())
}

/** 拆成 (r, g, b)；非法返回 null。 */
fun hexToRgb(hex: String): Triple<Int, Int, Int>? {
    if (!isValidHex(hex)) return null
    val v = hex.trim().removePrefix("#").toLong(16)
    return Triple(((v shr 16) and 0xFF).toInt(), ((v shr 8) and 0xFF).toInt(), (v and 0xFF).toInt())
}

/**
 * 三通道拼回 `#RRGGBB`，越界自动夹到 0..255。
 *
 * 手写 hex 拼接而不是 `"#%02X%02X%02X".format(...)`：`String.format` 跟随默认 Locale，
 * 在阿拉伯语等区域会把数字格式化成非 ASCII 码位，下发到车端就是非法 hex。
 */
fun rgbToHex(r: Int, g: Int, b: Int): String {
    val sb = StringBuilder(7)
    sb.append('#')
    listOf(r, g, b).forEach { channel ->
        val v = channel.coerceIn(0, 255)
        sb.append(HexDigits[(v shr 4) and 0x0F])
        sb.append(HexDigits[v and 0x0F])
    }
    return sb.toString()
}

private const val HexDigits = "0123456789ABCDEF"

/** HSV：色相 0..360 度，饱和度/明度 0..1（与 Color.colorToHSV 同口径，但不依赖 Android）。 */
data class HsvColor(val hueDeg: Float, val saturation: Float, val value: Float)

/** hex → HSV；非法输入当作纯黑。 */
fun hexToHsv(hex: String): HsvColor {
    val rgb = hexToRgb(hex) ?: return HsvColor(0f, 0f, 0f)
    val rf = rgb.first / 255f
    val gf = rgb.second / 255f
    val bf = rgb.third / 255f
    val maxC = maxOf(rf, gf, bf)
    val minC = minOf(rf, gf, bf)
    val delta = maxC - minC
    val hue = when {
        delta == 0f -> 0f
        maxC == rf -> 60f * (((gf - bf) / delta) % 6f)
        maxC == gf -> 60f * (((bf - rf) / delta) + 2f)
        else -> 60f * (((rf - gf) / delta) + 4f)
    }
    val saturation = if (maxC == 0f) 0f else delta / maxC
    return HsvColor(
        hueDeg = if (hue < 0f) hue + 360f else hue,
        saturation = saturation.coerceIn(0f, 1f),
        value = maxC.coerceIn(0f, 1f)
    )
}

/** HSV → `#RRGGBB`；色相按 360 取模，S/V 夹到 0..1。 */
fun hsvToHex(color: HsvColor): String {
    val h = ((color.hueDeg % 360f) + 360f) % 360f
    val s = color.saturation.coerceIn(0f, 1f)
    val v = color.value.coerceIn(0f, 1f)
    val c = v * s
    val x = c * (1f - abs(((h / 60f) % 2f) - 1f))
    val m = v - c
    val (r1, g1, b1) = when {
        h < 60f -> Triple(c, x, 0f)
        h < 120f -> Triple(x, c, 0f)
        h < 180f -> Triple(0f, c, x)
        h < 240f -> Triple(0f, x, c)
        h < 300f -> Triple(x, 0f, c)
        else -> Triple(c, 0f, x)
    }
    return rgbToHex(
        ((r1 + m) * 255f).roundToInt(),
        ((g1 + m) * 255f).roundToInt(),
        ((b1 + m) * 255f).roundToInt()
    )
}

/**
 * 保留 [baseHex] 的色相，只换饱和度/明度。
 *
 * 这就是「色板定色相 + 两个滑条微调」的实现：色板点一下拿到一个可辨认的色相，
 * 饱和/明度滑条在这条色相上继续收窄，用户不用去拨 0..360 的色相滑条（窄卡片放不下）。
 */
fun applyHsvToHex(baseHex: String, saturation: Float, value: Float): String {
    val base = hexToHsv(baseHex)
    return hsvToHex(
        HsvColor(
            hueDeg = base.hueDeg,
            saturation = saturation.coerceIn(0f, 1f),
            value = value.coerceIn(0f, 1f)
        )
    )
}

/** 当前颜色在色板里的下标（精确命中，大小写不敏感）；没有命中返回 -1。 */
fun nearestSwatchIndex(hex: String, swatches: List<String> = PaletteSwatchHexes): Int {
    if (!isValidHex(hex)) return -1
    val target = normalizeHex(hex)
    return swatches.indexOfFirst { normalizeHex(it) == target }
}

/**
 * 拆「0 穹光呼吸」这种列表名 → (编号, 纯名称)。
 * 编号拆不出来时返回 (null, 原名)，调用方用列表下标兜底，绝不显示空字符串。
 */
fun splitLightModeLabel(raw: String): Pair<Int?, String> {
    val text = raw.trim()
    if (text.isEmpty()) return null to raw
    val digits = text.takeWhile { it.isDigit() }
    if (digits.isEmpty()) return null to text
    val rest = text.drop(digits.length).trim()
    return digits.toIntOrNull() to rest.ifEmpty { text }
}

/** 一套三色草稿，顺序固定 [bg, primary, secondary]（与协议字段同序，避免再排一次）。 */
data class PaletteDraft(
    val bg: String,
    val primary: String,
    val secondary: String
) {
    fun hexOf(slot: PaletteSlot): String = when (slot) {
        PaletteSlot.BACKGROUND -> bg
        PaletteSlot.PRIMARY -> primary
        PaletteSlot.SECONDARY -> secondary
    }

    fun withHex(slot: PaletteSlot, hex: String): PaletteDraft {
        val n = normalizeHex(hex)
        return when (slot) {
            PaletteSlot.BACKGROUND -> copy(bg = n)
            PaletteSlot.PRIMARY -> copy(primary = n)
            PaletteSlot.SECONDARY -> copy(secondary = n)
        }
    }

    /** 下发顺序，直接对应 `set_light_pal` 的 bg / primary / secondary 三个字段。 */
    fun toWire(): List<String> = listOf(bg, primary, secondary)
}

/** 该模式的出厂草稿。 */
fun factoryDraft(mode: Int): PaletteDraft {
    val f = factoryPaletteFor(mode)
    return PaletteDraft(normalizeHex(f[0]), normalizeHex(f[1]), normalizeHex(f[2]))
}

/**
 * 车端回读优先，缺失回落出厂色。
 *
 * 回读 `CarRuntimeConfig.lightPalettes` 已经是 [bg, primary, secondary]
 * （CarNetworkClient.kt 解析 lightPalettes 数组时按固件顺序写入），这里不再重排。
 */
fun paletteDraftOf(modePalettes: Map<Int, List<String>>, mode: Int): PaletteDraft {
    val f = factoryPaletteFor(mode)
    val read = modePalettes[mode]
    return PaletteDraft(
        bg = normalizeHex(read?.getOrNull(0) ?: f[0]),
        primary = normalizeHex(read?.getOrNull(1) ?: f[1]),
        secondary = normalizeHex(read?.getOrNull(2) ?: f[2])
    )
}

/**
 * 面板状态机。
 *
 * - [draft]：正在编辑的三色（本地态，改它不下发）
 * - [saved]：最后一次真正写入车端 NVS 的三色（`dirty` 靠它算）
 * - [openSlot]：当前展开调色的那一行（同一时刻只展开一行，窄卡片放不下两套滑条）
 */
data class PalettePanelState(
    val draft: PaletteDraft,
    val saved: PaletteDraft,
    val openSlot: PaletteSlot? = null
) {
    /** 有未保存到车端的改动。 */
    val dirty: Boolean get() = draft != saved

    /** 下发顺序 [bg, primary, secondary]。 */
    fun wire(): List<String> = draft.toWire()
}

/** 进入某个灯效的配色面板：以车端回读为准，没有回读就是出厂色。 */
fun palettePanelInit(modePalettes: Map<Int, List<String>>, mode: Int): PalettePanelState {
    val draft = paletteDraftOf(modePalettes, mode)
    return PalettePanelState(draft = draft, saved = draft, openSlot = null)
}

/** 点一行：没展开就展开它，已展开同一行则收起（点别的行直接切过去）。 */
fun palettePanelToggle(state: PalettePanelState, slot: PaletteSlot): PalettePanelState =
    state.copy(openSlot = if (state.openSlot == slot) null else slot)

/** 收起当前展开的行。 */
fun palettePanelClose(state: PalettePanelState): PalettePanelState = state.copy(openSlot = null)

/** 点色板：只改当前展开那一行的颜色；没有展开行时忽略（不会误改其它槽）。 */
fun palettePanelPickSwatch(state: PalettePanelState, hex: String): PalettePanelState {
    val slot = state.openSlot ?: return state
    return state.copy(draft = state.draft.withHex(slot, hex))
}

/** 拖饱和/明度滑条：保留该槽当前色相。 */
fun palettePanelSetHsv(
    state: PalettePanelState,
    slot: PaletteSlot,
    saturation: Float,
    value: Float
): PalettePanelState = state.copy(
    draft = state.draft.withHex(slot, applyHsvToHex(state.draft.hexOf(slot), saturation, value))
)

/** 保存成功后把草稿记成基线（dirty 归零）。 */
fun palettePanelMarkSaved(state: PalettePanelState): PalettePanelState =
    state.copy(saved = state.draft)

/** 恢复该灯效出厂色：草稿与基线一起回到出厂值，展开行保持不动。 */
fun palettePanelReset(state: PalettePanelState, mode: Int): PalettePanelState {
    val f = factoryDraft(mode)
    return state.copy(draft = f, saved = f)
}
