package com.esp32s3.car.audio

import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.round

/**
 * 蜂鸣器可播放的一个音符：freqHz 为频率（Hz，0 表示休止），durationMs 为时长（毫秒）。
 */
data class BuzzerNote(val freqHz: Int, val durationMs: Int)

// ---- 全局上限保护常量（文件私有，供 object 及其嵌套类共用）----
private const val MAX_FILE_BYTES = 2 * 1024 * 1024   // 文件最大 2MB
private const val MAX_EVENTS = 200_000              // 事件数上限
private const val MAX_NOTES_PER_TRACK = 20_000      // 单轨音符数上限
private const val MAX_TRACKS = 512                  // 轨道数硬上限（防御恶意文件）
private const val DEFAULT_TEMPO_US = 500_000        // 缺省 tempo：每拍 500000 微秒

/**
 * 标准 MIDI 文件（SMF）解析器。
 * 仅使用 Kotlin 标准库，不依赖任何 Android API 或第三方库。
 * 解析失败一律返回 null，不向 UI 抛异常。
 */
object MidiParser {
    /** 单条音轨的统计信息，index 为原始轨号（0-based）。 */
    data class TrackInfo(
        val index: Int,
        val name: String,
        val noteCount: Int,
        val avgPitch: Int,
        val minPitch: Int,
        val maxPitch: Int
    )

    /** 解析结果：notesByTrack 按原始轨号占位，长度=文件轨数；tracks 只列有音符轨。 */
    data class Song(
        val tracks: List<TrackInfo>,
        val notesByTrack: List<List<BuzzerNote>>
    )

    // ---- 内部中间结构 ----

    /** tempo 分段点：某 tick 起生效的“微秒/拍”。 */
    private data class TempoPoint(val tick: Long, val usPerQuarter: Int)

    /** 解析阶段的原始音符（tick 时间域）。 */
    private data class RawNote(val startTick: Long, val endTick: Long, val pitch: Int)

    /** 带绝对起始时刻的音符（毫秒时间域），仅供 selectMelody 内部使用。 */
    private data class TimedNote(
        val freqHz: Int,
        val pitch: Int,
        val startMs: Long,
        val durationMs: Int
    )

    /** selectMelody 的可变工作单元。 */
    private class WorkNote(
        var freqHz: Int,
        val pitch: Int,
        var startMs: Long,
        var durationMs: Int
    ) {
        fun copy(): WorkNote = WorkNote(freqHz, pitch, startMs, durationMs)
    }

    /** 单条轨道在解析过程中的累积状态。 */
    private class TrackData(val index: Int) {
        var name: String = ""
        var endTick: Long = 0L
        val notes = ArrayList<RawNote>()
        val active = HashMap<Int, Long>() // key = channel * 128 + note，value = 按下时的 tick

        /** 添加一个音符；超出单轨上限则截断（只保留前 N 个）。 */
        fun addNote(start: Long, end: Long, pitchValue: Int) {
            if (notes.size >= MAX_NOTES_PER_TRACK) return
            val safeEnd = if (end < start) start else end
            notes.add(RawNote(start, safeEnd, pitchValue and 0x7F))
        }
    }

    /** 跨轨道共享的解析状态：tempo 点全集 + 事件计数 + 中止标志。 */
    private class ParseState(val ppq: Int) {
        val tempos = ArrayList<TempoPoint>()
        var events = 0
        var aborted = false
    }

    /** tick -> 毫秒 的分段积分换算器。 */
    private class TempoMap(points: List<TempoPoint>, private val ppq: Int) {
        private val sorted: List<TempoPoint> = points.sortedBy { it.tick }

        fun toMs(tick: Long): Long {
            var ms = 0.0
            var prev = 0L
            var us = DEFAULT_TEMPO_US
            for (pt in sorted) {
                if (pt.tick <= prev) {
                    us = pt.usPerQuarter // 同一 tick 的重复点：只更新 tempo
                    continue
                }
                if (pt.tick > tick) break
                ms += (pt.tick - prev).toDouble() * us / (ppq.toDouble() * 1000.0)
                prev = pt.tick
                us = pt.usPerQuarter
            }
            if (tick > prev) {
                ms += (tick - prev).toDouble() * us / (ppq.toDouble() * 1000.0)
            }
            return maxOf(0L, round(ms).toLong())
        }
    }

    /**
     * parse() 与 selectMelody() 之间的私有旁路表。
     * 对外契约 BuzzerNote 不含起始时刻，而单音化需要真实的 tick->ms 时间信息，
     * 因此按 Song 的对象身份缓存每轨的起始时刻；调用方自行构造 Song 时（缓存未命中），
     * 退化为“按 duration 顺序排列、无间隙”的估算。
     */
    private val timingCache = HashMap<Int, List<List<TimedNote>>>()

    // ---- 公开 API ----

    /** 解析 SMF 字节数组；任何越界/畸形数据都返回 null。 */
    fun parse(bytes: ByteArray): Song? {
        if (bytes.isEmpty() || bytes.size > MAX_FILE_BYTES) return null

        var pos = 0
        // 1) MThd 头块：校验魔数与紧随其后的 4 字节长度
        if (!matchesMagic(bytes, pos, "MThd")) return null
        val headerLen = readU32(bytes, pos + 4) ?: return null
        if (headerLen < 6L || headerLen > (bytes.size - pos - 8).toLong()) return null
        pos += 8

        val format = readU16(bytes, pos) ?: return null
        val trackCount = readU16(bytes, pos + 2) ?: return null
        val division = readU16(bytes, pos + 4) ?: return null
        if (format > 2) return null
        pos += 6 + (headerLen - 6).toInt()
        if (pos > bytes.size) return null

        val state = ParseState(resolvePpq(division))
        val tracks = ArrayList<TrackData>()
        val trackLimit = minOf(MAX_TRACKS, maxOf(1, trackCount))

        // 2) 顺序扫描所有 chunk
        while (pos + 8 <= bytes.size && tracks.size < trackLimit) {
            if (!matchesMagic(bytes, pos, "MTrk")) {
                // 未知 chunk：按长度跳过
                val skip = readU32(bytes, pos + 4) ?: return null
                if (skip < 0L || pos + 8L + skip > bytes.size.toLong()) return null
                pos += (8L + skip).toInt()
                continue
            }
            val len = readU32(bytes, pos + 4) ?: return null
            if (len < 0L || pos + 8L + len > bytes.size.toLong()) return null
            val end = (pos + 8L + len).toInt()
            val td = parseTrack(bytes, pos + 8, end, tracks.size, state) ?: return null
            tracks.add(td)
            pos = end
            if (state.aborted) break // 事件数超限：截断，保留已解析部分
        }

        // 3) tempo map 跨轨共享，把 tick 时间域转换为毫秒时间域
        val tempoMap = TempoMap(state.tempos, state.ppq)
        val infos = ArrayList<TrackInfo>()
        val notesByTrack = ArrayList<List<BuzzerNote>>()
        val timing = ArrayList<List<TimedNote>>()

        for (td in tracks) {
            // 位置对齐：notesByTrack/timing 必须以原始轨号为下标（空轨填占位）。
            // 否则遇到 tempo 轨在前的标准 format-1 文件，选轨会整体错位一格。
            while (notesByTrack.size <= td.index) {
                notesByTrack.add(emptyList())
                timing.add(emptyList())
            }
            if (td.notes.isEmpty()) continue // 只列有音符的轨
            td.notes.sortWith(
                compareBy<RawNote> { it.startTick }
                    .thenBy { it.pitch }
                    .thenBy { it.endTick }
            )
            val pitches = ArrayList<Int>(td.notes.size)
            val buzzer = ArrayList<BuzzerNote>(td.notes.size)
            val timed = ArrayList<TimedNote>(td.notes.size)
            for (n in td.notes) {
                pitches.add(n.pitch)
                val startMs = tempoMap.toMs(n.startTick)
                val endMs = tempoMap.toMs(n.endTick)
                val durationMs = maxOf(0L, endMs - startMs).toInt()
                val freq = freqOf(n.pitch)
                buzzer.add(BuzzerNote(freq, durationMs))
                timed.add(TimedNote(freq, n.pitch, startMs, durationMs))
            }
            val avg = round(pitches.sum().toDouble() / pitches.size).toInt()
            infos.add(
                TrackInfo(
                    index = td.index,
                    name = td.name,
                    noteCount = td.notes.size,
                    avgPitch = avg,
                    minPitch = pitches.minOrNull() ?: 0,
                    maxPitch = pitches.maxOrNull() ?: 0
                )
            )
            notesByTrack[td.index] = buzzer
            timing[td.index] = timed
        }

        val song = Song(infos, notesByTrack)
        if (timingCache.size > 32) timingCache.clear() // 防止长时间运行时缓存膨胀
        timingCache[System.identityHashCode(song)] = timing
        return song
    }

    /**
     * 取指定轨，做单音化与后处理后返回可直接下发给蜂鸣器的序列。
     * octaveShift 为半音数（±12 等），作用于 MIDI 音号；speed 限制在 0.5..2.0。
     */
    fun selectMelody(
        song: Song,
        trackIndex: Int,
        octaveShift: Int = 0,
        speed: Float = 1.0f
    ): List<BuzzerNote> {
        val source = song.notesByTrack.getOrNull(trackIndex) ?: return emptyList()
        if (source.isEmpty()) return emptyList()

        // 1) 还原带起始时刻的音符列表
        val cached = timingCache[System.identityHashCode(song)]?.getOrNull(trackIndex)
        val work = ArrayList<WorkNote>(source.size)
        if (cached != null && cached.size == source.size) {
            for (tn in cached) work.add(WorkNote(tn.freqHz, tn.pitch, tn.startMs, tn.durationMs))
        } else {
            var t = 0L
            for (n in source) {
                work.add(WorkNote(n.freqHz, pitchFromFreq(n.freqHz), t, n.durationMs))
                t += maxOf(0, n.durationMs).toLong()
            }
        }
        work.sortWith(compareBy<WorkNote> { it.startMs }.thenBy { it.pitch })

        // 2) 同 tick 起音只保留最高音高
        val candidates = ArrayList<WorkNote>()
        var i = 0
        while (i < work.size) {
            var best = work[i]
            var j = i + 1
            while (j < work.size && work[j].startMs == work[i].startMs) {
                if (work[j].pitch > best.pitch) best = work[j]
                j++
            }
            candidates.add(best)
            i = j
        }

        // 3) 重叠：把前一个音截断到后一个音的起始时刻
        val mono = ArrayList<WorkNote>()
        for (wn in candidates) {
            val cur = wn.copy()
            if (mono.isNotEmpty()) {
                val prev = mono[mono.size - 1]
                if (cur.startMs < prev.startMs + prev.durationMs) {
                    prev.durationMs = maxOf(0, (cur.startMs - prev.startMs).toInt())
                }
            }
            if (cur.durationMs > 0) mono.add(cur)
        }

        // 4) 移调 + 速度缩放
        val sp = speed.coerceIn(0.5f, 2.0f).toDouble()
        for (wn in mono) {
            wn.freqHz = freqOf(wn.pitch + octaveShift)
            wn.durationMs = round(wn.durationMs.toDouble() * sp).toInt()
        }

        // 5) 生成顺序序列：间隙用休止表示；同音且间隔 <10ms 时做断奏处理
        val seq = ArrayList<BuzzerNote>()
        var k = 0
        while (k < mono.size) {
            val cur = mono[k]
            if (cur.durationMs <= 0) {
                k++
                continue
            }
            seq.add(BuzzerNote(clampFreq(cur.freqHz), clampDur(cur.durationMs)))
            if (k + 1 < mono.size) {
                val next = mono[k + 1]
                val gap = maxOf(0L, next.startMs - (cur.startMs + cur.durationMs))
                if (cur.freqHz == next.freqHz && gap < 10L) {
                    // 从本音时长中扣出 gap 变成休止，前后音总时长不变
                    var gapMs = clampArt(round(cur.durationMs * 0.15).toInt())
                    gapMs = minOf(gapMs, maxOf(0, cur.durationMs - 10))
                    if (gapMs > 0) {
                        seq[seq.size - 1] = BuzzerNote(clampFreq(cur.freqHz), clampDur(cur.durationMs - gapMs))
                        seq.add(BuzzerNote(0, clampDur(gapMs)))
                    }
                } else if (gap >= 10L) {
                    seq.add(BuzzerNote(0, clampDur(minOf(gap, Int.MAX_VALUE.toLong()).toInt())))
                }
            }
            k++
        }

        // 6) 合并相邻同频且无间隙的音（中间有休止符则不会被跨越合并），累加上限 5000
        val merged = ArrayList<BuzzerNote>()
        for (n in seq) {
            if (merged.isNotEmpty()) {
                val last = merged[merged.size - 1]
                if (last.freqHz == n.freqHz) {
                    merged[merged.size - 1] = BuzzerNote(last.freqHz, minOf(5000, last.durationMs + n.durationMs))
                    continue
                }
            }
            merged.add(n)
        }
        return merged
    }

    // ---- 私有辅助函数（全部带边界检查，不抛 IndexOutOfBounds）----

    /** 读取大端无符号 16 位。 */
    private fun readU16(bytes: ByteArray, pos: Int): Int? {
        if (pos < 0 || pos + 2 > bytes.size) return null
        return ((bytes[pos].toInt() and 0xFF) shl 8) or (bytes[pos + 1].toInt() and 0xFF)
    }

    /** 读取大端无符号 24 位。 */
    private fun readU24(bytes: ByteArray, pos: Int): Int? {
        if (pos < 0 || pos + 3 > bytes.size) return null
        return ((bytes[pos].toInt() and 0xFF) shl 16) or
            ((bytes[pos + 1].toInt() and 0xFF) shl 8) or
            (bytes[pos + 2].toInt() and 0xFF)
    }

    /** 读取大端无符号 32 位，以 Long 返回。 */
    private fun readU32(bytes: ByteArray, pos: Int): Long? {
        if (pos < 0 || pos + 4 > bytes.size) return null
        return ((bytes[pos].toLong() and 0xFFL) shl 24) or
            ((bytes[pos + 1].toLong() and 0xFFL) shl 16) or
            ((bytes[pos + 2].toLong() and 0xFFL) shl 8) or
            (bytes[pos + 3].toLong() and 0xFFL)
    }

    /** 读取变长量（VLQ），最多 4 字节；返回 (值, 新的位置)。 */
    private fun readVlq(bytes: ByteArray, pos: Int, limit: Int = bytes.size): Pair<Int, Int>? {
        var p = pos
        var value = 0L
        var count = 0
        while (true) {
            if (p < 0 || p >= limit || p >= bytes.size || count >= 4) return null
            val b = bytes[p].toInt() and 0xFF
            p++
            value = (value shl 7) or (b and 0x7F).toLong()
            if (value > 0x7FFFFFFFL) return null
            if ((b and 0x80) == 0) return Pair(value.toInt(), p)
            count++
        }
    }

    /** 校验 chunk 魔数（ASCII）。 */
    private fun matchesMagic(bytes: ByteArray, pos: Int, magic: String): Boolean {
        if (pos < 0 || pos + 4 > bytes.size) return false
        for (i in 0..3) {
            if (bytes[pos + i] != magic[i].code.toByte()) return false
        }
        return true
    }

    /** 计算每拍 tick 数：正数即 PPQ；负数按 SMPTE 的 fps * ticks/frame 换算，兜底 30fps。 */
    private fun resolvePpq(division: Int): Int {
        if ((division and 0x8000) == 0) {
            return if (division > 0) division else 480
        }
        val fps = -(division.toShort().toInt() shr 8) // SMPTE 高位是负 fps
        val ticksPerFrame = division and 0xFF
        val f = if (fps > 0) fps else 30
        val t = if (ticksPerFrame > 0) ticksPerFrame else 24
        val v = f * t
        return if (v > 0) v else 480
    }

    /** MIDI 音号 -> 频率（Hz），A4(69)=440Hz。 */
    private fun freqOf(pitch: Int): Int {
        val p = pitch.coerceIn(0, 127)
        return round(440.0 * 2.0.pow((p - 69) / 12.0)).toInt()
    }

    /** 频率 -> 最近的 MIDI 音号（缓存未命中时的兜底）。 */
    private fun pitchFromFreq(freq: Int): Int {
        if (freq <= 0) return 60
        return round(69.0 + 12.0 * log2(freq / 440.0)).toInt().coerceIn(0, 127)
    }

    private fun clampFreq(freq: Int): Int = freq.coerceIn(0, 8000)
    private fun clampDur(ms: Int): Int = ms.coerceIn(10, 5000)
    private fun clampArt(ms: Int): Int = ms.coerceIn(10, 25)

    /** 解析单条轨道的事件流；畸形数据返回 null。 */
    private fun parseTrack(
        bytes: ByteArray,
        start: Int,
        end: Int,
        index: Int,
        state: ParseState
    ): TrackData? {
        val td = TrackData(index)
        var p = start
        var tick = 0L
        var running = -1 // running status
        var reachedEnd = false

        while (p < end && !state.aborted) {
            // delta-time（VLQ）
            val (delta, nextPos) = readVlq(bytes, p, end) ?: return null
            tick += delta.toLong()
            p = nextPos
            if (p >= end) return null // 有时间增量但没有状态字节

            var status = bytes[p].toInt() and 0xFF
            if ((status and 0x80) == 0) {
                // 使用 running status，当前字节是数据字节，p 不前进
                if (running < 0) return null
                status = running
            } else {
                p++
                // Meta / SysEx / 任何系统消息都要清空 running status
                if (status >= 0xF0) running = -1 else running = status
            }

            when (status shr 4) {
                0x8, 0x9 -> {
                    // Note Off / Note On：2 个数据字节
                    if (p + 2 > end) return null
                    val note = bytes[p].toInt() and 0x7F
                    val velocity = bytes[p + 1].toInt() and 0x7F
                    p += 2
                    val channel = status and 0x0F
                    if (channel != 9) { // 过滤 channel 10（0-based 索引 9）的鼓轨
                        val key = channel * 128 + note
                        val isNoteOn = (status shr 4) == 0x9 && velocity > 0 // velocity=0 视为 note-off
                        val pressedAt = td.active.remove(key)
                        if (pressedAt != null) td.addNote(pressedAt, tick, note) // 重触发也先关闭旧音
                        if (isNoteOn) td.active[key] = tick
                    }
                }
                0xF -> {
                    // 系统类消息：统一清空 running status（已在上面清过）
                    running = -1
                    when (status) {
                        0xFF -> {
                            // Meta 事件：type + VLQ 长度 + data
                            if (p >= end) return null
                            val type = bytes[p].toInt() and 0xFF
                            p++
                            val (metaLen, metaPos) = readVlq(bytes, p, end) ?: return null
                            p = metaPos
                            if (p + metaLen > end) return null
                            when (type) {
                                0x51 -> { // Set Tempo：3 字节微秒/拍
                                    if (metaLen >= 3) {
                                        val us = readU24(bytes, p) ?: return null
                                        state.tempos.add(TempoPoint(tick, us))
                                    }
                                }
                                0x03 -> { // Track Name：UTF-8，解不出用空串
                                    val decoded = try {
                                        String(bytes, p, metaLen, Charsets.UTF_8)
                                    } catch (e: Exception) {
                                        ""
                                    }
                                    if (td.name.isEmpty() && decoded.isNotEmpty()) td.name = decoded
                                }
                                0x2F -> { // End of Track
                                    td.endTick = tick
                                    reachedEnd = true
                                }
                            }
                            p += metaLen
                        }
                        0xF0, 0xF7 -> {
                            // SysEx：VLQ 长度 + data
                            val (sysexLen, sysexPos) = readVlq(bytes, p, end) ?: return null
                            p = sysexPos
                            if (p + sysexLen > end) return null
                            p += sysexLen
                        }
                        else -> {
                            // 其它系统公共/实时消息：按固定长度跳过数据字节
                            val skip = when (status) {
                                0xF1, 0xF3 -> 1
                                0xF2 -> 2
                                else -> 0
                            }
                            if (p + skip > end) return null
                            p += skip
                        }
                    }
                }
                else -> {
                    // 其它通道声音消息：0xC0/0xD0 为 1 个数据字节，其余为 2 个
                    val high = status shr 4
                    val dataLen = if (high == 0xC || high == 0xD) 1 else 2
                    if (p + dataLen > end) return null
                    p += dataLen
                }
            }

            state.events++
            if (state.events > MAX_EVENTS) {
                state.aborted = true
                break
            }
            if (reachedEnd) break
        }

        // 曲终强制关闭所有悬挂音；无 note-off 的音给到曲尾的时长
        val finalTick = if (reachedEnd) td.endTick else tick
        for ((key, noteStart) in td.active) {
            val channel = key / 128
            val note = key % 128
            if (channel == 9) continue
            td.addNote(noteStart, finalTick, note)
        }
        td.active.clear()
        return td
    }
}
