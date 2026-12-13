package com.esp32s3.car.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

/**
 * B-001 回归测试：MIDI 选轨必须按**原始轨号**取音符。
 *
 * 缺陷历史（2026-12-10，rc6 修复）：`notesByTrack` 原先只追加非空轨，
 * 而 `TrackInfo.index` 是原始轨号。标准 format-1 MIDI 的第 0 轨通常是
 * 只有 tempo 元事件的空轨，于是「列表显示 #1..#4、实际播放 #2..#5」整体错位，
 * 最后一轨取不到音符，UI 报「该轨没有可用音符」。
 *
 * 本测试在 CI（`gradle testDebugUnitTest`）里跑，不需要模拟器/真机。
 */
class MidiParserTrackIndexTest {

    // ---------------- SMF 构造 ----------------

    private fun vlq(n0: Int): ByteArray {
        val buf = ArrayList<Int>()
        var n = n0
        buf.add(n and 0x7F)
        n = n shr 7
        while (n > 0) {
            buf.add((n and 0x7F) or 0x80)
            n = n shr 7
        }
        val out = ByteArray(buf.size)
        for (i in buf.indices) out[i] = buf[buf.size - 1 - i].toByte()
        return out
    }

    /** 一条音符轨：每个 pair 为（MIDI 音高，时长 ms），默认 tempo 500000µs/拍、480 tick/拍。 */
    private fun noteTrack(name: String, notes: List<Pair<Int, Int>>): ByteArray {
        val body = ByteArrayOutputStream()
        val nameBytes = name.toByteArray(Charsets.UTF_8)
        body.write(vlq(0))                       // 每个事件都必须以 delta-time 开头
        body.write(byteArrayOf(0xFF.toByte(), 0x03))
        body.write(vlq(nameBytes.size))
        body.write(nameBytes)
        for ((pitch, ms) in notes) {
            val ticks = Math.round(ms * 1000.0 * 480.0 / 500_000.0).toInt()
            body.write(vlq(0))
            body.write(byteArrayOf(0x90.toByte(), pitch.toByte(), 100))
            body.write(vlq(ticks))
            body.write(byteArrayOf(0x80.toByte(), pitch.toByte(), 0))
        }
        body.write(vlq(0))
        body.write(byteArrayOf(0xFF.toByte(), 0x2F.toByte(), 0x00)) // end of track
        val b = body.toByteArray()
        val out = ByteArrayOutputStream()
        out.write("MTrk".toByteArray(Charsets.US_ASCII))
        out.write(byteArrayOf((b.size shr 24).toByte(), (b.size shr 16).toByte(), (b.size shr 8).toByte(), b.size.toByte()))
        out.write(b)
        return out.toByteArray()
    }

    private fun smf(tracks: List<ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        out.write("MThd".toByteArray(Charsets.US_ASCII))
        out.write(byteArrayOf(0, 0, 0, 6, 0, 1))                    // format 1
        out.write(byteArrayOf(0, tracks.size.toByte()))              // ntracks
        out.write(byteArrayOf(0x01, 0xE0.toByte()))                  // division 480 (0x01E0，2 字节)
        tracks.forEach { out.write(it) }
        return out.toByteArray()
    }

    /** 与实车测试文件同构：第 0 轨空（只有 tempo/end-of-track），后面 4 条音符轨。 */
    private fun songWithLeadingEmptyTrack(): MidiParser.Song {
        val empty = noteTrack("tempo", emptyList())
        val a = noteTrack("A-long", listOf(69 to 1500, 76 to 300))   // 440Hz 1.5s + 659Hz 300ms
        val b = noteTrack("B-two", listOf(69 to 150, 72 to 150))     // 440 + 523
        val c = noteTrack("C-one", listOf(55 to 1200))               // 196
        val d = noteTrack("D-three", listOf(81 to 150, 79 to 150, 76 to 150))
        val song = MidiParser.parse(smf(listOf(empty, a, b, c, d)))
        requireNotNull(song) { "测试构造的 MIDI 应能被解析" }
        return song
    }

    // ---------------- 用例 ----------------

    @Test
    fun notesByTrackIsIndexedByOriginalTrackNumber() {
        val song = songWithLeadingEmptyTrack()
        assertEquals("5 条 MTrk 都应出现在 tracks 里", 5, song.tracks.size)
        assertEquals("空轨也占一个位置", 5, song.notesByTrack.size)
        assertTrue("第 0 轨（tempo）应为空", song.notesByTrack[0].isEmpty())
        assertEquals("第 1 轨 2 个音", 2, song.notesByTrack[1].size)
        assertEquals("第 2 轨 2 个音", 2, song.notesByTrack[2].size)
        assertEquals("第 3 轨 1 个音", 1, song.notesByTrack[3].size)
        assertEquals("第 4 轨 3 个音", 3, song.notesByTrack[4].size)
    }

    @Test
    fun trackInfoIndexMatchesItsNotes() {
        val song = songWithLeadingEmptyTrack()
        // UI 只列非空轨，但 index 必须是原始轨号
        val listed = song.tracks.filter { it.noteCount > 0 }
        assertEquals(4, listed.size)
        assertEquals(listOf(1, 2, 3, 4), listed.map { it.index })
        for (info in listed) {
            val notes = MidiParser.selectMelody(song, info.index, 0, 1.0f)
            assertEquals("轨 ${info.index} 的选轨结果应与 trackInfo.noteCount 一致", info.noteCount, notes.size)
            assertFalse("轨 ${info.index} 不应被判为空", notes.isEmpty())
        }
    }

    @Test
    fun selectingEmptyTempoTrackYieldsNothingInsteadOfStealingAnotherTrack() {
        val song = songWithLeadingEmptyTrack()
        assertTrue("空轨应返回空列表，而不是错位取到别的轨", MidiParser.selectMelody(song, 0, 0, 1.0f).isEmpty())
    }

    @Test
    fun longNoteKeepsItsDuration() {
        val song = songWithLeadingEmptyTrack()
        val notes = MidiParser.selectMelody(song, 1, 0, 1.0f)
        assertEquals(2, notes.size)
        assertEquals("长音音高 69 → 440Hz", 440, notes[0].freqHz)
        val ms = notes[0].durationMs
        assertTrue("长音应约 1500ms（实测 $ms）", ms in 1350..1650)
    }

    @Test
    fun invalidDataReturnsNull() {
        assertNull(MidiParser.parse(byteArrayOf(1, 2, 3, 4)))
    }
    @Test
    fun threeHundredNoteTrackIsNotTruncatedAtParseTime() {
        val empty = noteTrack("tempo", emptyList())
        val many = noteTrack("many-300", List(300) { (60 + it % 12) to 120 })
        val song = requireNotNull(MidiParser.parse(smf(listOf(empty, many))))
        assertEquals("解析层不应把 300 音截成 128", 300, song.notesByTrack[1].size)
        assertEquals(300, MidiParser.selectMelody(song, 1, 0, 1.0f).size)
        assertEquals(300, song.tracks[1].noteCount)
    }
}
