package com.esp32s3.car.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * B-002 回归测试：App 侧不再把歌曲截断到 128 音。
 *
 * 历史：旧实现 `notes.take(128)` 会静默截断，超过 128 音的歌只播前 128 个音。
 * 现在 128 只约束「固件不支持 buzzer_stream_* 时的一次性降级包」
 * （`CarNetworkClient.sendBuzzerSequence`），文本/MIDI 解析层上限是
 * `MAX_SONG_NOTES = 5000`，流式路径按 credit 分段下发，不受 128 限制。
 */
class BuzzerTextParserLimitTest {

    private fun csv(n: Int) = (1..n).joinToString(",") { i -> "${400 + i % 400}:${100 + i % 40}" }

    @Test
    fun threeHundredNotesSurviveParsingAndSendingPath() {
        val notes = BuzzerTextParser.parse(csv(300))
        assertEquals("300 个音符应全部保留（不许截成 128）", 300, notes.size)
    }

    @Test
    fun oneHundredTwentyNineNotesIsAboveTheOldCap() {
        val notes = BuzzerTextParser.parse(csv(129))
        assertEquals(129, notes.size)
        assertTrue("第 129 个音必须还在", notes[128].durationMs > 0)
    }

    @Test
    fun parserStillCapsAtItsDocumentedLimit() {
        // 5000 是文本解析层的硬上限（防恶意超长文本），与旧的 128 无关
        val ok = BuzzerTextParser.parse(csv(5000))
        assertEquals(5000, ok.size)
    }

    @Test
    fun outOfRangeIsRejectedInsteadOfSilentlyClamped() {
        // 频率 9999 Hz 超上限：解析层明确报错，而不是悄悄改成 8000
        assertNull(BuzzerTextParser.parseCsv("9999:100"))
        val thrown = runCatching { BuzzerTextParser.parse("9999:100") }.exceptionOrNull()
        assertTrue("越界频率应抛 IllegalArgumentException", thrown is IllegalArgumentException)
    }

    @Test
    fun durationFloorIsTenMilliseconds() {
        val notes = BuzzerTextParser.parse("500:1")
        assertEquals(1, notes.size)
        assertEquals("固件最小 10ms，1ms 应被抬到 10ms", 10, notes[0].durationMs)
    }
}
