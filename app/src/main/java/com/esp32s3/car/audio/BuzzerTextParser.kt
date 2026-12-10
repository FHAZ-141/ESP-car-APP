package com.esp32s3.car.audio

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import kotlin.math.pow
import kotlin.math.roundToInt

// 说明：数据类 BuzzerNote（freqHz: Int, durationMs: Int）由同包 MidiParser.kt 声明。
// Kotlin 同一包内的顶层同名类只允许一处声明，本文件直接复用，避免 duplicate class。

/**
 * 蜂鸣器文本解析器（纯 Kotlin，无 Android Context / Compose 依赖）。
 *
 * 支持三种用户输入，统一产出 `List<BuzzerNote>`（`freqHz == 0` 表示休止）：
 *
 * 1. `f:ms` CSV：`440:366,659:366,0:90`，可跨行、带空格，用换行/逗号/分号分隔；
 * 2. 简谱：`1 2 3 5 | 6 5 3 -`，支持 `#/b` 变音、`'/,` 八度、`-` 延长、`_` 减半、
 *    `[1 3 5]` 和弦取最高音，以及 `tempo=140` / `bpm=140` / `base=C5` 行内指令；
 * 3. JSON：`{"notes":[{"f":440,"ms":366}]}` 或裸数组，兼容 `freq/freq_hz/note`、`dur/duration`。
 *
 * 所有解析结果最后都会 clamp 到固件可接受范围：`freqHz ∈ 0..8000`、`durationMs ∈ 10..5000`。
 * 单首上限 [MAX_SONG_NOTES]（5000，方案文档 §5.5），简谱 / CSV / JSON 三种格式统一适用，
 * 超出即抛 [IllegalArgumentException] 并给出音数，**不静默截断**。三个上限的区别见常量注释。
 */
object BuzzerTextParser {

    /** 固件 `BuzzerNote` 的频率上限。 */
    private const val FREQ_MIN = 0
    private const val FREQ_MAX = 8000

    /** 固件单音符时长范围（下限 10ms 与 hw_drivers.cpp 换音间隙一致）。 */
    private const val MS_MIN = 10
    private const val MS_MAX = 5000

    /**
     * 单首解析上限（方案文档 §5.5）。三种输入格式（简谱 / CSV / JSON）统一用这一个值，
     * 超出即拒绝并给出可展示的原因，**不静默截断**。
     *
     * 注意区分三个上限，不要混用：
     * - 本值 5000：App 侧「一首歌最多能解析多少音」，超出直接报错；
     * - `CarNetworkClient.MAX_SONG_NOTES = 240`：车端 NVS 单首存量，存盘时截断并提示；
     * - `BUZZER_MAX_SEQ = 128`：旧命令 `buzzer_seq` 单条容量，只在降级路径生效。
     */
    const val MAX_SONG_NOTES = 5000

    /** 默认每拍 500ms，即 ♩=120。 */
    private const val DEFAULT_BEAT_MS = 500.0

    /** 自动识别全部失败时的统一错误。 */
    private const val MSG_UNRECOGNIZED = "无法识别格式，请使用 频率:毫秒、简谱或 JSON"

    /** 默认主音：1 = C5 ≈ 523.25 Hz（取整后 523 Hz）。 */
    private val DEFAULT_BASE_HZ = 440.0 * 2.0.pow(3.0 / 12.0)

    private val CSV_PAIR_REGEX = Regex("""(\d+)\s*[:：]\s*(\d+)""")
    private val NOTE_BASE_REGEX = Regex("""^([A-Ga-g])([#b]?)(\d{1,2})?$""")
    private val NUMERIC_BASE_REGEX = Regex("""^\d+(\.\d+)?$""")
    private val WHITESPACE_REGEX = Regex("""\s+""")
    private val DIRECTIVE_KEYS = arrayOf("tempo", "bpm", "base")

    // ------------------------------------------------------------------
    // 入口：自动识别
    // ------------------------------------------------------------------

    /**
     * 按「JSON → CSV → 简谱」的顺序自动识别并解析。
     *
     * 首字符是 `{`/`[` 时先试 JSON；解析失败会继续往下试（简谱首行可能正好是
     * 和弦 `[1 3 5]`，不能因为首字符是 `[` 就判死）。三种格式都不成立时抛
     * [IllegalArgumentException]，消息可直接显示给用户。
     */
    fun parse(text: String): List<BuzzerNote> {
        val src = text.trim()
        if (src.isEmpty()) throw IllegalArgumentException(MSG_UNRECOGNIZED)

        // 1) JSON：对象或裸数组
        if (src.startsWith('{') || src.startsWith('[')) {
            fromJson(src)?.let { return checkLimit(it, "JSON") }
        }

        // 2) CSV：整段只能由「数字:数字」和分隔符组成
        if (extractCsvPairs(src) != null) {
            return try {
                checkLimit(parseCsvInternal(src), "频率:时长")
            } catch (e: CsvFormatException) {
                // 结构对但数值越界时给出具体原因，比笼统的「无法识别」更好用
                throw IllegalArgumentException(e.message ?: MSG_UNRECOGNIZED)
            }
        }

        // 3) 简谱兜底
        parseJianpu(src)?.let { return checkLimit(it, "简谱") }

        throw IllegalArgumentException(MSG_UNRECOGNIZED)
    }

    // ------------------------------------------------------------------
    // 格式 A：f:ms 文本
    // ------------------------------------------------------------------

    /**
     * 只解析纯 `f:ms` 文本；任何不合法（含越界）都返回 null。
     *
     * 允许的输入范围：频率 0..8000 Hz（0 = 休止），时长 1..5000 ms。
     * 输出会把时长下限抬到 10 ms（固件最小值），其余原样保留。
     */
    fun parseCsv(text: String): List<BuzzerNote>? = try {
        checkLimit(parseCsvInternal(text), "频率:时长")
    } catch (e: CsvFormatException) {
        null
    }

    /**
     * 三种输入格式共用的单首上限检查：超出 [MAX_SONG_NOTES] 直接拒绝并说明音数。
     *
     * 这里刻意抛异常而不是 `take(n)`——静默截断会让用户以为整首已导入，
     * 而车端存盘上限（240）另有明确的截断提示，两者不能混为一谈。
     */
    private fun checkLimit(notes: List<BuzzerNote>, format: String): List<BuzzerNote> {
        if (notes.size > MAX_SONG_NOTES) {
            throw IllegalArgumentException(
                "$format 太多：解析出 ${notes.size} 个音，单首上限 $MAX_SONG_NOTES 个"
            )
        }
        return notes
    }

    /** CSV 结构/数值错误；[parse] 会把它转成用户可读的 [IllegalArgumentException]。 */
    private class CsvFormatException(message: String) : Exception(message)

    private fun parseCsvInternal(text: String): List<BuzzerNote> {
        val pairs = extractCsvPairs(text) ?: throw CsvFormatException(MSG_UNRECOGNIZED)
        val out = ArrayList<BuzzerNote>(pairs.size)
        for ((freq, ms) in pairs) {
            if (freq < FREQ_MIN || freq > FREQ_MAX) {
                throw CsvFormatException("频率超出范围：${freq} Hz（允许 0..8000，0 表示休止）")
            }
            if (ms < 1 || ms > MS_MAX) {
                throw CsvFormatException("时长超出范围：${ms} ms（允许 1..5000）")
            }
            out.add(BuzzerNote(freq, ms.coerceIn(MS_MIN, MS_MAX)))
        }
        return out
    }

    /**
     * 提取全部 `数字:数字` 音符对；音符对之间只允许空白与 `,` `;` `，` `；`，
     * 出现其它字符就返回 null（说明这段文本不是 CSV）。
     */
    private fun extractCsvPairs(text: String): List<Pair<Int, Int>>? {
        if (!text.contains(':') && !text.contains('：')) return null
        val pairs = ArrayList<Pair<Int, Int>>()
        var cursor = 0
        for (match in CSV_PAIR_REGEX.findAll(text)) {
            if (!isCsvSeparator(text, cursor, match.range.first)) return null
            val freq = match.groupValues[1].toIntOrNull() ?: return null
            val ms = match.groupValues[2].toIntOrNull() ?: return null
            pairs.add(freq to ms)
            cursor = match.range.last + 1
        }
        if (pairs.isEmpty()) return null
        if (!isCsvSeparator(text, cursor, text.length)) return null
        return pairs
    }

    private fun isCsvSeparator(text: String, from: Int, to: Int): Boolean {
        var i = from
        while (i < to) {
            val c = text[i]
            val ok = c.isWhitespace() || c == ',' || c == ';' || c == '，' || c == '；'
            if (!ok) return false
            i++
        }
        return true
    }

    // ------------------------------------------------------------------
    // 格式 C：JSON
    // ------------------------------------------------------------------

    /** 序列化成固件 `buzzer_seq` 使用的紧凑 JSON，不输出任何多余空白。 */
    fun toJson(notes: List<BuzzerNote>): String {
        val sb = StringBuilder(notes.size * 26 + 16)
        sb.append("{\"notes\":[")
        for (i in notes.indices) {
            if (i > 0) sb.append(',')
            sb.append("{\"f\":").append(notes[i].freqHz)
                .append(",\"ms\":").append(notes[i].durationMs).append('}')
        }
        sb.append("]}")
        return sb.toString()
    }

    /**
     * 解析 JSON，格式不对返回 null。
     *
     * 顶层兼容 `{"notes":[...]}` 与裸数组 `[...]`；单条音符兼容键名
     * `f/freq/freq_hz/note` 与 `ms/dur/duration`。频率不在 0..8000、时长不在
     * 0..5000 的条目视为失败；解析成功时把时长下限抬到 10 ms。
     *
     * 本函数不校验单首音数上限（供 [parse] 内部按需检查），直接调用它拿到的列表
     * 可能超过 [MAX_SONG_NOTES]。
     */
    fun fromJson(json: String): List<BuzzerNote>? {
        val src = json.trim()
        if (src.isEmpty()) return null
        return try {
            val array = when {
                src.startsWith('{') -> JSONObject(src).optJSONArray("notes") ?: return null
                src.startsWith('[') -> JSONArray(src)
                else -> return null
            }
            val out = ArrayList<BuzzerNote>(array.length())
            for (i in 0 until array.length()) {
                val item = array.optJSONObject(i) ?: return null
                val freq = pickInt(item, "f", "freq", "freq_hz", "note") ?: return null
                val ms = pickInt(item, "ms", "dur", "duration") ?: return null
                if (freq < FREQ_MIN || freq > FREQ_MAX) return null
                if (ms < 0 || ms > MS_MAX) return null
                out.add(BuzzerNote(freq, ms.coerceIn(MS_MIN, MS_MAX)))
            }
            out
        } catch (e: JSONException) {
            null
        }
    }

    /** 在若干候选键里取第一个存在的整数值；数字字符串也接受，缺失返回 null。 */
    private fun pickInt(obj: JSONObject, vararg keys: String): Int? {
        for (key in keys) {
            if (!obj.has(key) || obj.isNull(key)) continue
            val value = obj.opt(key)
            return when (value) {
                is Int -> value
                is Number -> value.toDouble().roundToInt()
                is String -> value.trim().toIntOrNull()
                else -> null
            }
        }
        return null
    }

    // ------------------------------------------------------------------
    // 格式 B：简谱
    // ------------------------------------------------------------------

    /**
     * 解析简谱；没有任何有效音符（例如整篇都是歌词）时返回 null。
     *
     * 超过 [MAX_SONG_NOTES] 时抛 [IllegalArgumentException]，消息可直接展示给用户。
     */
    fun parseJianpu(text: String): List<BuzzerNote>? {
        val raw = parseJianpuRaw(text) ?: return null
        return finalizeJianpu(raw)
    }

    /** 简谱解析状态：拍长与主音频率会随行内指令变化，按行顺序生效。 */
    private class JianpuState(var beatMs: Double, var baseHz: Double)

    /** 未做同音断奏与钳位的原始音符。 */
    private data class RawNote(val freqHz: Int, val ms: Int)

    /** 一次音符词法解析的结果，[end] 为下一个待处理下标。 */
    private data class NoteToken(val freqHz: Int, val beats: Double, val end: Int)

    /** 和弦括号的解析结果：只保留最高音及其拍数。 */
    private data class ChordPick(val freqHz: Int, val beats: Double)

    /** 形如 `tempo=140` / `bpm=140` / `base=C5` 的行内指令。 */
    private data class Directive(val key: String, val value: String, val end: Int)

    private fun parseJianpuRaw(text: String): List<RawNote>? {
        val state = JianpuState(DEFAULT_BEAT_MS, DEFAULT_BASE_HZ)
        val out = ArrayList<RawNote>()
        val lines = text.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        for (rawLine in lines) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            val lineNotes = parseJianpuLine(line, state) ?: continue
            out.addAll(lineNotes)
        }
        return if (out.isEmpty()) null else out
    }

    /**
     * 解析一行简谱。返回 null 表示这行含非音符字符，按「整行忽略」处理，
     * 并且本行的 tempo/base 指令也一并丢弃（保持整行原子性）。
     */
    private fun parseJianpuLine(line: String, state: JianpuState): List<RawNote>? {
        var beatMs = state.beatMs
        var baseHz = state.baseHz
        val notes = ArrayList<RawNote>()
        var i = 0
        while (i < line.length) {
            val c = line[i]

            // 空白与小节线只排版，不产生音符
            if (c.isWhitespace() || c == '|' || c == '｜') {
                i++
                continue
            }

            val directive = readDirective(line, i)
            if (directive != null) {
                when (directive.key) {
                    "tempo", "bpm" -> {
                        val bpm = directive.value.toDoubleOrNull()
                        if (bpm != null && bpm >= 20.0 && bpm <= 400.0) {
                            beatMs = 60_000.0 / bpm
                        }
                    }
                    "base" -> {
                        parseBaseHz(directive.value)?.let { baseHz = it }
                    }
                }
                i = directive.end
                continue
            }

            // 和弦：[1 3 5] 只保留最高音
            if (c == '[') {
                val close = line.indexOf(']', i + 1)
                if (close < 0) return null
                val chord = parseChord(line.substring(i + 1, close), baseHz) ?: return null
                val ext = readExtensions(line, close + 1)
                notes.add(RawNote(chord.freqHz, toMs(chord.beats + ext.first, beatMs)))
                i = ext.second
                continue
            }

            // 单独出现的延长线：给上一音加一拍；行首没有上一音时忽略
            if (c == '-') {
                val last = notes.lastOrNull()
                if (last != null) {
                    notes[notes.size - 1] =
                        last.copy(ms = (last.ms + beatMs).roundToInt().coerceIn(1, MS_MAX))
                }
                i++
                continue
            }

            // 游离的八度记号（前面没有音符）：忽略
            if (c == '\'' || c == '’' || c == ',' || c == '，') {
                i++
                continue
            }

            val token = readNoteToken(line, i, baseHz) ?: return null
            val ext = readExtensions(line, token.end)
            notes.add(RawNote(token.freqHz, toMs(token.beats + ext.first, beatMs)))
            i = ext.second
        }
        state.beatMs = beatMs
        state.baseHz = baseHz
        return notes
    }

    /**
     * 读取 `tempo=140` / `bpm=140` / `base=C5` 形式的前缀指令；不是指令返回 null。
     * 要求指令位于词边界，避免把 `cutempo=1` 之类误判成指令。
     */
    private fun readDirective(s: String, start: Int): Directive? {
        if (start > 0 && s[start - 1].isLetterOrDigit()) return null
        for (key in DIRECTIVE_KEYS) {
            if (!s.regionMatches(start, key, 0, key.length, ignoreCase = true)) continue
            var i = start + key.length
            while (i < s.length && s[i].isWhitespace()) i++
            if (i >= s.length || s[i] != '=') continue
            i++
            while (i < s.length && s[i].isWhitespace()) i++
            val valueStart = i
            while (i < s.length && isDirectiveValueChar(s[i])) i++
            if (i == valueStart) return null
            return Directive(key.lowercase(), s.substring(valueStart, i), i)
        }
        return null
    }

    private fun isDirectiveValueChar(c: Char): Boolean =
        c.isLetterOrDigit() || c == '#' || c == '.' || c == '-' || c == '+'

    /** 解析和弦内容：逐个音符取最高频，时值取括号内最长者。 */
    private fun parseChord(content: String, baseHz: Double): ChordPick? {
        val parts = content.trim().split(WHITESPACE_REGEX)
        var bestFreq = -1
        var maxBeats = 0.0
        var found = false
        for (part in parts) {
            if (part.isEmpty()) continue
            val token = readNoteToken(part, 0, baseHz) ?: return null
            if (token.end != part.length) return null
            found = true
            if (token.freqHz > bestFreq) bestFreq = token.freqHz
            if (token.beats > maxBeats) maxBeats = token.beats
        }
        if (!found) return null
        return ChordPick(bestFreq, maxBeats)
    }

    /**
     * 读取一个音符：`[#|b]音级[八度后缀][_减时]`。
     * 音级为 1..7（C D E F G A B 相对主音）或 0（休止）；非法返回 null。
     */
    private fun readNoteToken(s: String, start: Int, baseHz: Double): NoteToken? {
        var i = start
        var accidental = 0
        if (i < s.length && (s[i] == '#' || s[i] == 'b')) {
            accidental = if (s[i] == '#') 1 else -1
            i++
        }
        if (i >= s.length) return null
        val degree = s[i]
        if (degree < '0' || degree > '7') return null
        i++

        // 八度：' 升、, 降，可重复多个
        var octave = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '\'' || c == '’') {
                octave++
                i++
            } else if (c == ',' || c == '，') {
                octave--
                i++
            } else {
                break
            }
        }

        // 减时：_ 每多一个再减半（1_ = 半拍，1__ = 四分之一拍）
        var halves = 0
        while (i < s.length && s[i] == '_') {
            halves++
            i++
        }
        val beats = 0.5.pow(halves.toDouble())

        if (degree == '0') {
            // 休止符没有音高，不允许带变音记号
            if (accidental != 0) return null
            return NoteToken(0, beats, i)
        }

        val semitone = when (degree) {
            '1' -> 0
            '2' -> 2
            '3' -> 4
            '4' -> 5
            '5' -> 7
            '6' -> 9
            '7' -> 11
            else -> return null
        }
        val hz = baseHz * 2.0.pow((semitone + accidental + 12 * octave) / 12.0)
        val freq = hz.roundToInt().coerceIn(FREQ_MIN, FREQ_MAX)
        if (freq <= 0) return null
        return NoteToken(freq, beats, i)
    }

    /** 读取音符后面的延长线（允许跨空格），返回 (延长拍数, 新下标)。 */
    private fun readExtensions(s: String, start: Int): Pair<Int, Int> {
        var i = start
        var count = 0
        while (i < s.length) {
            val c = s[i]
            if (c.isWhitespace()) {
                i++
                continue
            }
            if (c == '-') {
                count++
                i++
                continue
            }
            break
        }
        return count to i
    }

    /** 拍数换算成毫秒；此阶段先压到 1..5000，避免单音过长撑爆。 */
    private fun toMs(beats: Double, beatMs: Double): Int =
        (beats * beatMs).roundToInt().coerceIn(1, MS_MAX)

    /**
     * 解析主音基准：`C5` / `A4` / `F#4` / `Bb3`，也接受直接给 Hz（如 `523`）。
     * 省略八度时按第 5 八度处理；非法返回 null。
     */
    private fun parseBaseHz(value: String): Double? {
        val v = value.trim()
        if (v.isEmpty()) return null
        if (NUMERIC_BASE_REGEX.matches(v)) return v.toDoubleOrNull()
        val m = NOTE_BASE_REGEX.matchEntire(v) ?: return null
        val letter = m.groupValues[1][0].uppercaseChar()
        val semitone = when (letter) {
            'C' -> 0
            'D' -> 2
            'E' -> 4
            'F' -> 5
            'G' -> 7
            'A' -> 9
            'B' -> 11
            else -> return null
        }
        val accidental = when (m.groupValues[2]) {
            "#" -> 1
            "b" -> -1
            else -> 0
        }
        val octave = m.groupValues[3].toIntOrNull() ?: 5
        val midi = (octave + 1) * 12 + semitone + accidental
        return 440.0 * 2.0.pow((midi - 69) / 12.0)
    }

    /**
     * 简谱后处理：同音断奏 + 统一钳位。
     *
     * 固件只在「换音」时插 10ms 间隙，同频相邻会被听成一个长音，所以这里主动插
     * 休止符：`gap = clamp(round(prevMs * 0.15), 10, 25)`，并从**前一个音**里扣除
     * 同样的毫秒数，保证总时长不变。前音太短、扣不出间隙时改为直接合并
     * （累加，上限 5000ms），避免出现 0 时长音符。
     */
    private fun finalizeJianpu(raw: List<RawNote>): List<BuzzerNote> {
        val out = ArrayList<BuzzerNote>(raw.size + raw.size / 4)
        for (note in raw) {
            val freq = note.freqHz.coerceIn(FREQ_MIN, FREQ_MAX)
            val ms = note.ms.coerceIn(MS_MIN, MS_MAX)
            val prev = out.lastOrNull()
            if (freq != 0 && prev != null && prev.freqHz == freq) {
                val gap = (prev.durationMs * 0.15).roundToInt().coerceIn(10, 25)
                if (prev.durationMs - gap >= MS_MIN) {
                    out[out.size - 1] = BuzzerNote(prev.freqHz, prev.durationMs - gap)
                    out.add(BuzzerNote(0, gap))
                    out.add(BuzzerNote(freq, ms))
                } else {
                    // 前音已短到扣不出间隙：直接合并，保证不出现 0/负时长
                    out[out.size - 1] =
                        BuzzerNote(prev.freqHz, (prev.durationMs + ms).coerceAtMost(MS_MAX))
                }
            } else {
                out.add(BuzzerNote(freq, ms))
            }
        }
        return checkLimit(out, "简谱")
    }

    // ------------------------------------------------------------------
    // 工具
    // ------------------------------------------------------------------

    /**
     * 把音符列表按 [size] 切成非空批次（默认 64，与 `buzzer_stream_append` 单批上限一致）。
     * 空列表返回空结果；每批都是独立副本，便于放到后台线程使用。
     */
    fun chunk(notes: List<BuzzerNote>, size: Int = 64): List<List<BuzzerNote>> {
        require(size > 0) { "分批大小必须大于 0" }
        if (notes.isEmpty()) return emptyList()
        val batches = ArrayList<List<BuzzerNote>>((notes.size + size - 1) / size)
        var from = 0
        while (from < notes.size) {
            val to = minOf(from + size, notes.size)
            batches.add(notes.subList(from, to).toList())
            from = to
        }
        return batches
    }
}
