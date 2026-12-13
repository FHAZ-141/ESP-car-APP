package com.esp32s3.car.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * T-001「每个灯效独立配色面板」的纯逻辑回归测试。
 *
 * 这一层刻意不碰 Android：`LightPaletteEditor.kt` 里没有任何 android.* / androidx.* import，
 * 所以这些用例能在 JVM（`testDebugUnitTest`）里直接跑，不需要 Robolectric。
 *
 * 覆盖四类真会出错的地方：
 * 1. hex ↔ RGB ↔ HSV 往返换算（滑条拖到边界、非法的车端回读值）
 * 2. 色板取色与下标（16 色不许重复、命中要大小写不敏感）
 * 3. 面板状态机（改色不污染基线、预览不置 dirty、保存才置 dirty、恢复默认回到出厂）
 * 4. 出厂三色表与固件 `kFactoryModePalettes` 逐值一致（顺序 [bg, primary, secondary]）
 */
class LightPaletteEditorTest {

    // ---------- 1. hex / RGB / HSV ----------

    @Test
    fun hexRoundTripsThroughRgb() {
        listOf("#000000", "#FFFFFF", "#00D4FF", "#C4A574", "#0A0A0A").forEach { hex ->
            val rgb = hexToRgb(hex)!!
            assertEquals("$hex 经 RGB 往返必须不变", hex, rgbToHex(rgb.first, rgb.second, rgb.third))
        }
    }

    @Test
    fun rgbToHexClampsOutOfRangeChannels() {
        assertEquals("#000000", rgbToHex(-5, -1, -100))
        assertEquals("#FFFFFF", rgbToHex(300, 999, 256))
    }

    @Test
    fun normalizeHexIsCaseInsensitiveAndAcceptsMissingHash() {
        assertEquals("#00D4FF", normalizeHex("00d4ff"))
        assertEquals("#00D4FF", normalizeHex("#00D4FF"))
        assertEquals("#00D4FF", normalizeHex("  #00d4ff  "))
    }

    @Test
    fun invalidHexFallsBackInsteadOfThrowing() {
        listOf(null, "", "#12345", "#GGGGGG", "not-a-color", "#1234567").forEach { bad ->
            assertFalse("应判为非法: $bad", isValidHex(bad))
            assertEquals("非法输入必须回落兜底色", PaletteFallbackHex, normalizeHex(bad))
            assertNull("非法输入没有 RGB", hexToRgb(bad ?: ""))
        }
    }

    @Test
    fun signedSixCharInputIsRejected() {
        // 回归：旧实现用 toLongOrNull(16)，"-12345" 是 6 个字符且能被解析成负数，
        // 会被当成合法色，移位取通道后得到垃圾色再下发到车端。
        listOf("-12345", "+12345", "  -FFF0").forEach { bad ->
            assertFalse("带符号的 6 字符输入必须判非法: $bad", isValidHex(bad))
            assertEquals(PaletteFallbackHex, normalizeHex(bad))
        }
    }

    @Test
    fun rgbToHexIsLocaleIndependentAndUpperCase() {
        // 回归：String.format 跟随默认 Locale，某些区域会输出非 ASCII 数字
        assertEquals("#00D4FF", rgbToHex(0, 212, 255))
        assertEquals("#ABCDEF", rgbToHex(0xAB, 0xCD, 0xEF))
        assertEquals("必须大写且以 # 开头", 7, rgbToHex(1, 2, 3).length)
        assertEquals("#010203", rgbToHex(1, 2, 3))
    }

    @Test
    fun hsvRoundTripsForPureHues() {
        // 纯色相是最容易被 ±1 取整误差破坏的一组：色相必须落回原值
        val cases = mapOf(
            "#FF0000" to 0f, "#FFFF00" to 60f, "#00FF00" to 120f,
            "#00FFFF" to 180f, "#0000FF" to 240f, "#FF00FF" to 300f
        )
        cases.forEach { (hex, hue) ->
            val hsv = hexToHsv(hex)
            assertEquals("$hex 色相", hue, hsv.hueDeg, 0.5f)
            assertEquals("$hex 饱和", 1f, hsv.saturation, 0.01f)
            assertEquals("$hex 明度", 1f, hsv.value, 0.01f)
            assertEquals("$hex 往返必须不变", hex, hsvToHex(hsv))
        }
    }

    @Test
    fun blackHasZeroSaturationAndValue() {
        val hsv = hexToHsv("#000000")
        assertEquals(0f, hsv.saturation, 0f)
        assertEquals(0f, hsv.value, 0f)
        assertEquals("#000000", hsvToHex(hsv))
    }

    @Test
    fun whiteHasZeroSaturationFullValue() {
        val hsv = hexToHsv("#FFFFFF")
        assertEquals(0f, hsv.saturation, 0f)
        assertEquals(1f, hsv.value, 0f)
        assertEquals("#FFFFFF", hsvToHex(hsv))
    }

    @Test
    fun applyHsvKeepsHueAndClampsInputs() {
        // 滑条可能拖到边界外（Compose 的 Slider 在 steps=0 时也可能给到 1.0000001）
        val bright = applyHsvToHex("#00D4FF", 1f, 1f)
        assertEquals("#00D4FF", bright)
        val clamped = applyHsvToHex("#00D4FF", 5f, -3f)
        assertEquals("饱和/明度越界必须夹到 0..1", "#000000", clamped)
    }

    @Test
    fun desaturatingAnySwatchReachesGrey() {
        PaletteSwatchHexes.forEach { hex ->
            val grey = applyHsvToHex(hex, 0f, 0.5f)
            // 饱和归零后只剩明度：R=G=B=127/128
            val rgb = hexToRgb(grey)!!
            assertEquals("$hex 去饱和后三通道应相等", rgb.first, rgb.second)
            assertEquals(rgb.second, rgb.third)
        }
    }

    // ---------- 2. 色板 ----------

    @Test
    fun swatchPaletteHasTwelveToSixteenDistinctColors() {
        assertTrue("色板数量应在 12..16", PaletteSwatchHexes.size in 12..16)
        val normalized = PaletteSwatchHexes.map { normalizeHex(it) }
        assertEquals("色板不许有重复色", normalized.size, normalized.toSet().size)
        normalized.forEach { assertTrue("色板每项都必须是合法 hex: $it", isValidHex(it)) }
    }

    @Test
    fun nearestSwatchIndexIsCaseInsensitive() {
        val idx = nearestSwatchIndex("#00d4ff")
        assertEquals("小写也应命中", 0, idx)
        assertEquals(PaletteSwatchHexes[0], normalizeHex(PaletteSwatchHexes[idx]))
    }

    @Test
    fun nearestSwatchIndexMissReturnsMinusOne() {
        assertEquals(-1, nearestSwatchIndex("#123456"))
        assertEquals(-1, nearestSwatchIndex("bad"))
    }

    // ---------- 3. 出厂表 ----------

    @Test
    fun factoryPalettesCoverAllTwelveModesInWireOrder() {
        assertEquals("固件 LIGHT_MODE_COUNT 是 12", 12, FactoryModeCount)
        (0 until FactoryModeCount).forEach { mode ->
            val p = factoryPaletteFor(mode)
            assertEquals("mode $mode 必须正好三色 [bg, primary, secondary]", 3, p.size)
            p.forEach { assertTrue("mode $mode 的颜色必须合法: $it", isValidHex(it)) }
        }
    }

    @Test
    fun factoryPalettesMatchFirmwareTable() {
        // 真源：esp32s3_car_fw/src/lighting_engine.cpp 的 kFactoryModePalettes。
        // 改固件出厂色时这条用例会红，提醒同步 App 侧镜像表。
        val expected = mapOf(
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
        expected.forEach { (mode, hexes) ->
            assertEquals("mode $mode 出厂三色必须与固件一致", hexes, factoryPaletteFor(mode))
        }
    }

    @Test
    fun unknownModeFallsBackWithoutCrashing() {
        val p = factoryPaletteFor(99)
        assertEquals(3, p.size)
        assertEquals(PaletteFallbackHex, p[0])
        assertTrue("未知模式也要给一句可读兜底", lightMotionSummaryFor(99).isNotEmpty())
    }

    @Test
    fun everyModeHasAReadOnlyMotionSummary() {
        (0 until FactoryModeCount).forEach { mode ->
            val text = lightMotionSummaryFor(mode)
            assertTrue("mode $mode 必须有运动/状态说明", text.isNotEmpty())
            assertNotEquals("mode $mode 不应落到未知模式兜底", lightMotionSummaryFor(99), text)
        }
    }

    // ---------- 4. 草稿与面板状态机 ----------

    @Test
    fun draftUsesWireOrderBgPrimarySecondary() {
        val d = PaletteDraft("#010203", "#040506", "#070809")
        assertEquals(listOf("#010203", "#040506", "#070809"), d.toWire())
        assertEquals("#010203", d.hexOf(PaletteSlot.BACKGROUND))
        assertEquals("#040506", d.hexOf(PaletteSlot.PRIMARY))
        assertEquals("#070809", d.hexOf(PaletteSlot.SECONDARY))
    }

    @Test
    fun withHexOnlyTouchesTheGivenSlot() {
        val d = PaletteDraft("#010203", "#040506", "#070809")
        val next = d.withHex(PaletteSlot.PRIMARY, "#00d4ff")
        assertEquals("#00D4FF", next.primary)
        assertEquals("改主色不许动背景", "#010203", next.bg)
        assertEquals("改主色不许动副色", "#070809", next.secondary)
    }

    @Test
    fun paletteDraftPrefersCarReadbackOverFactory() {
        val readback = mapOf(3 to listOf("#112233", "#445566", "#778899"))
        val d = paletteDraftOf(readback, 3)
        assertEquals("#112233", d.bg)
        assertEquals("#445566", d.primary)
        assertEquals("#778899", d.secondary)
    }

    @Test
    fun paletteDraftFallsBackPerFieldWhenReadbackIsShort() {
        // 车端只回了两个字段：缺的那个必须用出厂色补，不能变黑
        val readback = mapOf(3 to listOf("#112233", "#445566"))
        val d = paletteDraftOf(readback, 3)
        assertEquals("#112233", d.bg)
        assertEquals("#445566", d.primary)
        assertEquals(factoryPaletteFor(3)[2], d.secondary)
    }

    @Test
    fun panelInitIsCleanAndClosed() {
        val s = palettePanelInit(emptyMap(), 5)
        assertFalse("刚进面板不应有未保存改动", s.dirty)
        assertNull("刚进面板不应展开任何一行", s.openSlot)
        assertEquals(factoryPaletteFor(5), s.wire())
    }

    @Test
    fun togglingSameSlotTwiceClosesIt() {
        val s = palettePanelInit(emptyMap(), 0)
        val opened = palettePanelToggle(s, PaletteSlot.PRIMARY)
        assertEquals(PaletteSlot.PRIMARY, opened.openSlot)
        val closed = palettePanelToggle(opened, PaletteSlot.PRIMARY)
        assertNull(closed.openSlot)
    }

    @Test
    fun togglingAnotherSlotSwitchesInsteadOfStacking() {
        val s = palettePanelInit(emptyMap(), 0)
        val a = palettePanelToggle(s, PaletteSlot.PRIMARY)
        val b = palettePanelToggle(a, PaletteSlot.SECONDARY)
        assertEquals("窄卡片同一时刻只展开一行", PaletteSlot.SECONDARY, b.openSlot)
    }

    @Test
    fun pickingSwatchWithoutOpenSlotIsIgnored() {
        val s = palettePanelInit(emptyMap(), 0)
        val after = palettePanelPickSwatch(s, "#FF0000")
        assertEquals("没展开任何行时点色板不能误改颜色", s, after)
    }

    @Test
    fun pickingSwatchWritesOnlyTheOpenSlotAndDoesNotMarkDirtyAsSaved() {
        val s = palettePanelToggle(palettePanelInit(emptyMap(), 0), PaletteSlot.SECONDARY)
        val after = palettePanelPickSwatch(s, "#FF0000")
        assertEquals("#FF0000", after.draft.secondary)
        assertEquals("只改副色", factoryPaletteFor(0)[0], after.draft.bg)
        assertTrue("改了草稿就是 dirty", after.dirty)
        assertFalse("但还没保存", after.saved.secondary == "#FF0000")
    }

    @Test
    fun markSavedClearsDirtyAndKeepsColors() {
        val edited = palettePanelPickSwatch(
            palettePanelToggle(palettePanelInit(emptyMap(), 2), PaletteSlot.BACKGROUND),
            "#0A0A0A"
        )
        assertTrue(edited.dirty)
        val saved = palettePanelMarkSaved(edited)
        assertFalse("保存后 dirty 归零", saved.dirty)
        assertEquals("#0A0A0A", saved.wire()[0])
        assertEquals("保存不应收起展开行", PaletteSlot.BACKGROUND, saved.openSlot)
    }

    @Test
    fun resetReturnsBothDraftAndBaselineToFactory() {
        val edited = palettePanelPickSwatch(
            palettePanelToggle(palettePanelInit(emptyMap(), 7), PaletteSlot.PRIMARY),
            "#FF0000"
        )
        val saved = palettePanelMarkSaved(edited)
        val reset = palettePanelReset(saved, 7)
        assertEquals(factoryPaletteFor(7), reset.wire())
        assertFalse("恢复默认后草稿等于基线", reset.dirty)
    }

    @Test
    fun hsvSliderOnOpenSlotKeepsHueOfThatSlot() {
        // 色板定色相 → 滑条只动 S/V，这条是「色板 + 两根滑条」这套方案的核心不变量
        val base = "#00D4FF"
        val hueBefore = hexToHsv(base).hueDeg
        val s = palettePanelToggle(palettePanelInit(emptyMap(), 0), PaletteSlot.PRIMARY)
            .let { palettePanelPickSwatch(it, base) }
        val dimmed = palettePanelSetHsv(s, PaletteSlot.PRIMARY, 0.5f, 0.5f)
        val hueAfter = hexToHsv(dimmed.draft.primary).hueDeg
        assertEquals("滑条不许改色相", hueBefore, hueAfter, 1.0f)
        assertEquals(0.5f, hexToHsv(dimmed.draft.primary).saturation, 0.02f)
    }

    // ---------- 5. 列表名拆分 ----------

    @Test
    fun splitLabelSeparatesNumberFromName() {
        assertEquals(0 to "穹光呼吸", splitLightModeLabel("0 穹光呼吸"))
        assertEquals(11 to "离心光翼", splitLightModeLabel("11 离心光翼"))
    }

    @Test
    fun splitLabelWithoutNumberKeepsWholeText() {
        assertEquals(null to "穹光呼吸", splitLightModeLabel("穹光呼吸"))
        assertNull(splitLightModeLabel("穹光呼吸").first)
    }

    @Test
    fun splitLabelOnEmptyOrNumberOnlyDoesNotProduceBlankName() {
        val (n, name) = splitLightModeLabel("7")
        assertEquals("纯编号时也要拆出编号", 7, n ?: -1)
        assertEquals("纯编号时名称回落成原名，绝不显示空串", "7", name)
        assertEquals(null to "", splitLightModeLabel(""))
    }

    @Test
    fun slotOrderIsBackgroundPrimarySecondary() {
        assertEquals(
            listOf(PaletteSlot.BACKGROUND, PaletteSlot.PRIMARY, PaletteSlot.SECONDARY),
            PaletteSlot.ordered
        )
        assertEquals("bg", PaletteSlot.BACKGROUND.wireKey)
        assertEquals("primary", PaletteSlot.PRIMARY.wireKey)
        assertEquals("secondary", PaletteSlot.SECONDARY.wireKey)
    }

    @Test
    fun canaryProvesTheSuiteIsActuallyExecuted() {
        // 临时哨兵：验证 CI 真的会跑本文件的用例（而不是零用例也报绿）。
        // 推一次 CI 拿到 failure 后立即删除本用例并推回绿。
        assertEquals("哨兵：期望值故意写错，CI 必须红", "EXPECTED_RED", "ACTUAL_GREEN")
    }
}
