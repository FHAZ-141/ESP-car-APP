package com.esp32s3.car.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * B-001 回归测试：MIDI 选轨必须按**原始轨号**取音符。
 *
 * 缺陷历史（2026-12-10，rc6 修复）：`notesByTrack` 原先只追加非空轨，而
 * `TrackInfo.index` 是原始轨号。标准 format-1 MIDI 的第 0 轨通常只有 tempo 元事件，
 * 于是「列表显示 #1..#4、实际播放 #2..#5」整体错位，最后一轨取不到音符，
 * UI 报「该轨没有可用音符」。
 *
 * 夹具规范（见仓库根 `开发规范.md` §5）：夹具是**受版本控制的二进制资源文件**，
 * 由 `scripts/gen_midi_fixtures.py` 生成并经 `check_repo_rules.py` 校验哈希；
 * 测试代码**不得**手写二进制字面量、不得自建 SMF 解析/拼接逻辑。
 */
class MidiParserTrackIndexTest {

    private fun fixture(name: String): ByteArray {
        val stream = requireNotNull(javaClass.classLoader?.getResourceAsStream("fixtures/$name")) {
            "缺少测试夹具 fixtures/$name（先跑 scripts/gen_midi_fixtures.py）"
        }
        return stream.use { it.readBytes() }
    }

    private fun fiveTracks() = requireNotNull(MidiParser.parse(fixture("five_tracks.mid"))) {
        "夹具 five_tracks.mid 应能被解析"
    }

    @Test
    fun fiveTrackFixtureKeepsEmptyTempoTrackAsPositionInNotesByTrack() {
        val song = fiveTracks()
        // 语义要点（MidiParser.kt:170-208）：
        //  · notesByTrack 以「原始轨号」为下标，空轨也占位 → 长度 = 文件轨数 = 5
        //  · tracks（TrackInfo 列表）只列**有音符**的轨 → 长度 = 4，index 为原始轨号
        assertEquals("notesByTrack 必须按原始轨号占位", 5, song.notesByTrack.size)
        assertEquals("UI 列表只列有音符的轨", 4, song.tracks.size)
        assertTrue("第 0 轨（tempo）应为空", song.notesByTrack[0].isEmpty())
        assertEquals(2, song.notesByTrack[1].size)
        assertEquals(2, song.notesByTrack[2].size)
        assertEquals(1, song.notesByTrack[3].size)
        assertEquals(3, song.notesByTrack[4].size)
        assertEquals("TrackInfo 的 index 必须是原始轨号", listOf(1, 2, 3, 4), song.tracks.map { it.index })
    }

    @Test
    fun trackInfoIndexMatchesItsOwnNotes() {
        val song = fiveTracks()
        val listed = song.tracks.filter { it.noteCount > 0 }
        assertEquals("有音符的轨应被列出", 4, listed.size)
        assertEquals("TrackInfo.index 必须是原始轨号", listOf(1, 2, 3, 4), listed.map { it.index })
        for (info in listed) {
            assertEquals(
                "轨 ${info.index} 的 noteCount 与选轨结果必须一致",
                info.noteCount,
                MidiParser.selectMelody(song, info.index, 0, 1.0f).size
            )
        }
    }

    @Test
    fun selectingEmptyTempoTrackYieldsNothing() {
        assertTrue(MidiParser.selectMelody(fiveTracks(), 0, 0, 1.0f).isEmpty())
    }

    @Test
    fun longNoteKeepsItsDurationAndPitch() {
        val notes = MidiParser.selectMelody(fiveTracks(), 1, 0, 1.0f)
        assertEquals(2, notes.size)
        assertEquals("MIDI 69 → 440Hz", 440, notes[0].freqHz)
        assertTrue("1500ms 长音解析后应约 1500ms，实际 ${notes[0].durationMs}ms", notes[0].durationMs in 1400..1600)
        assertEquals("MIDI 76 → 659Hz", 659, notes[1].freqHz)
    }

    @Test
    fun threeHundredNotesAreNotTruncatedAtParseTime() {
        val song = requireNotNull(MidiParser.parse(fixture("many300.mid"))) {
            "夹具 many300.mid 应能被解析"
        }
        assertEquals("夹具是 2 轨：空 tempo + 300 音；TrackInfo 只列有音符的那条", 1, song.tracks.size)
        assertEquals("notesByTrack 按原始轨号占位", 2, song.notesByTrack.size)
        assertEquals("空轨仍为空", 0, song.notesByTrack[0].size)
        assertEquals("解析层不应把 300 音截断", 300, song.notesByTrack[1].size)
        assertEquals(1, song.tracks[0].index)
        assertEquals(300, song.tracks[0].noteCount)
        assertEquals(300, MidiParser.selectMelody(song, 1, 0, 1.0f).size)
    }

    @Test
    fun invalidDataReturnsNull() {
        assertNull(MidiParser.parse(byteArrayOf(1, 2, 3, 4)))
        assertNull(MidiParser.parse(ByteArray(0)))
    }

    @Test
    fun unknownTrackIndexYieldsNothingInsteadOfThrowing() {
        assertTrue(MidiParser.selectMelody(fiveTracks(), 99, 0, 1.0f).isEmpty())
        assertFalse(fiveTracks().notesByTrack[4].isEmpty())
    }
}
