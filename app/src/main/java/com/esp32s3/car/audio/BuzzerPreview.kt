package com.esp32s3.car.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.SystemClock

/*
 * 契约说明：data class BuzzerNote(val freqHz: Int, val durationMs: Int) 已由同包
 * MidiParser.kt 声明（签名与契约完全一致）。同一个 Kotlin 包内重复声明同名顶层类
 * 会触发 "Redeclaration" 编译错误，因此本文件直接复用该声明，不再重复定义。
 */

/**
 * 方波试听器：模拟无源蜂鸣器的音色，按“实际下发序列”逐音合成并播放。
 *
 * 实现要点：
 * - 44.1 kHz / 单声道 / PCM 16bit；方波幅度为满量程的 25%（约 ±8191），不给整体加包络；
 * - 相位在整个序列内连续累加，换音时不重置，避免边界爆音；
 *   仅在每个音符首尾各做约 2 ms 线性淡入淡出（可选项），压掉换音时的“咔哒”声；
 * - 长序列按 2048 采样一块“边合成边写”（WRITE_BLOCKING），不会一次性分配整段 PCM；
 * - 内部最多只持有一个 AudioTrack（懒加载），stop() 立即 pause→flush→stop→release；
 * - 不持有 Activity/Context，任何 AudioTrack 异常都内部吞掉，不影响 UI。
 */
object BuzzerPreview {

    /** 采样率：44.1 kHz */
    private const val SAMPLE_RATE = 44_100

    /** 每次合成的采样点数（不是字节数） */
    private const val BLOCK_SAMPLES = 2048

    /** 方波幅度：0.25 × Short.MAX_VALUE（32767 × 0.25 ≈ 8191） */
    private const val AMPLITUDE = 8191

    /** 低于该频率按静音处理（Hz） */
    private const val MIN_FREQ_HZ = 20

    /** 高于该频率按静音处理（Hz） */
    private const val MAX_FREQ_HZ = 8000

    /** 音符首尾的线性淡入淡出长度：约 2 ms（44100 × 0.002 ≈ 88 点）；置 0 可还原纯方波 */
    private const val FADE_SAMPLES = 88L

    /** 收尾等待硬件缓冲播完的上限（毫秒），防止个别设备播放头不前进时卡死 */
    private const val DRAIN_TIMEOUT_MS = 500L

    /** 状态锁：play/stop 与播放线程之间的状态切换都在这把锁下完成 */
    private val lock = Any()

    /** 是否正在播放（volatile，供 UI 线程无锁读取） */
    @Volatile
    private var playing = false

    /** 当前持有的 AudioTrack 包装；受 [lock] 保护写入，volatile 便于跨线程读取 */
    @Volatile
    private var holder: TrackHolder? = null

    /** 当前播放线程；仅用于收尾清理，不 join，避免阻塞调用方 */
    @Volatile
    private var worker: Thread? = null

    /** 当前这段播放的取消令牌；受 [lock] 保护 */
    private var session: PlaybackSession? = null

    /**
     * 是否有声音正在播放：play() 开始后为 true，播完或 stop() 后为 false。
     */
    val isPlaying: Boolean
        get() = playing

    /**
     * 播放一段音符序列（内部在后台线程合成，调用方立即返回、不阻塞）。
     *
     * 再次调用会先停掉上一段：旧线程检测到自己的令牌被取消后自行退出。
     * 传入空列表等价于只调用 [stop]。
     *
     * @param notes 待播放序列；freqHz 为 0、低于 20 Hz 或高于 8000 Hz 的音按静音处理，时长照常占用
     */
    fun play(notes: List<BuzzerNote>) {
        // 防御性拷贝：避免调用方随后修改列表，影响后台线程正在读取的序列
        val sequence = notes.toList()
        synchronized(lock) {
            // 先彻底停掉上一段，并在同一把锁内释放旧实例，避免新旧两段同时出声
            releaseHolder(detachLocked())
            if (sequence.isEmpty()) return

            val token = PlaybackSession()
            session = token
            playing = true
            val thread = Thread({ runPlayback(sequence, token) }, "BuzzerPreview")
            thread.isDaemon = true
            worker = thread
            try {
                thread.start()
            } catch (_: Throwable) {
                // 线程都起不来时回滚状态，避免 isPlaying 永远为 true
                session = null
                playing = false
                worker = null
            }
        }
    }

    /**
     * 立即停止：pause() → flush() → stop() → release() 并清空引用。
     * 正在写的后台线程检测到取消令牌后退出，异常全部内部消化。
     */
    fun stop() {
        val toRelease = synchronized(lock) { detachLocked() }
        releaseHolder(toRelease)
    }

    /**
     * 摘掉当前会话与 AudioTrack，返回待释放的实例。
     * 必须在持有 [lock] 时调用。
     */
    private fun detachLocked(): TrackHolder? {
        session?.stopRequested = true
        session = null
        playing = false
        val old = holder
        holder = null
        return old
    }

    /**
     * 播放线程主体：懒加载 AudioTrack → 分块合成写入 → 等缓冲播完 → 收尾。
     * 所有异常都在这里吞掉，绝不向 UI 抛。
     */
    private fun runPlayback(sequence: List<BuzzerNote>, token: PlaybackSession) {
        var myHolder: TrackHolder? = null
        try {
            if (token.stopRequested) return

            val minBufferBytes = AudioTrack.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            // 失败时返回负的错误码
            if (minBufferBytes <= 0) return

            // 至少容纳两个合成块，减少 write 阻塞抖动（每块 2048 点 × 2 字节）
            val bufferBytes = maxOf(minBufferBytes, BLOCK_SAMPLES * 2 * 2)

            // 跟随媒体音量，试听音量更可控；内容类型按提示音处理
            val attributes = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            val format = AudioFormat.Builder()
                .setSampleRate(SAMPLE_RATE)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .build()

            // 单例懒加载：真正要出声时才创建，同一时刻只保留这一个实例
            val track = AudioTrack.Builder()
                .setAudioAttributes(attributes)
                .setAudioFormat(format)
                .setBufferSizeInBytes(bufferBytes)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
            val trackHolder = TrackHolder(track)
            myHolder = trackHolder
            if (track.state != AudioTrack.STATE_INITIALIZED) return

            synchronized(lock) {
                // 创建期间可能已被 stop() 或新的 play() 取代
                if (token.stopRequested || session !== token) return
                holder = trackHolder
            }

            // 按契约在 play 前先 flush 一次（新建实例通常无残留，这里兜底）
            runCatching { track.flush() }
            track.play()

            val framesWritten = synthesize(track, sequence, token)
            // 等硬件把最后一块缓冲播完，避免尾音被 release() 直接切掉
            awaitDrain(track, token, framesWritten)
        } catch (_: Throwable) {
            // AudioTrack 初始化、写入或状态异常一律吞掉：试听失败不能影响 UI
        } finally {
            synchronized(lock) {
                if (holder === myHolder) holder = null
                if (session === token) {
                    session = null
                    playing = false
                }
                if (worker === Thread.currentThread()) worker = null
            }
            releaseHolder(myHolder)
        }
    }

    /**
     * 按 2048 采样一块循环合成并写入，返回已写入的帧数（单声道下 1 采样 = 1 帧）。
     *
     * 相位 phase 是跨音符共享的变量，换音时只换频率、不重置相位；
     * 静音段写 0 但仍按毫秒消耗采样，保证时长与下发序列严格一致。
     */
    private fun synthesize(track: AudioTrack, sequence: List<BuzzerNote>, token: PlaybackSession): Long {
        val buffer = ShortArray(BLOCK_SAMPLES)
        var framesWritten = 0L

        var noteIndex = 0
        var remaining = 0L   // 当前音剩余采样数
        var total = 0L       // 当前音总采样数（淡出用）
        var done = 0L        // 当前音已写采样数（淡入用）
        var freqHz = 0       // 0 表示静音段
        var fade = 0L
        var phase = 0.0      // 方波相位 [0, 1)，跨音符连续
        var hasNote = false

        // 取下一条“时长大于 0”的音符；时长非正的条目直接跳过
        fun loadNext(): Boolean {
            while (noteIndex < sequence.size) {
                val note = sequence[noteIndex++]
                val samples = samplesFor(note.durationMs)
                if (samples <= 0L) continue
                remaining = samples
                total = samples
                done = 0L
                freqHz = if (note.freqHz in MIN_FREQ_HZ..MAX_FREQ_HZ) note.freqHz else 0
                fade = minOf(FADE_SAMPLES, samples / 2L)
                return true
            }
            return false
        }

        hasNote = loadNext()
        while (hasNote) {
            if (token.stopRequested) return framesWritten
            var count = 0
            while (count < BLOCK_SAMPLES && hasNote) {
                if (remaining <= 0L) {
                    hasNote = loadNext()
                    continue
                }
                val sample: Short = if (freqHz == 0) {
                    0.toShort() // 静音：仍消耗时长
                } else {
                    val gain = edgeGain(done, total, fade)
                    val wave = if (phase < 0.5) AMPLITUDE else -AMPLITUDE
                    phase += freqHz.toDouble() / SAMPLE_RATE.toDouble()
                    if (phase >= 1.0) phase -= 1.0
                    (wave * gain).toInt().toShort()
                }
                buffer[count] = sample
                count++
                remaining--
                done++
            }
            if (count > 0) {
                val written = track.write(buffer, 0, count, AudioTrack.WRITE_BLOCKING)
                if (written < 0) return framesWritten
                framesWritten += written.toLong()
            }
        }
        return framesWritten
    }

    /** 毫秒 → 采样数（四舍五入）；非正时长返回 0。 */
    private fun samplesFor(durationMs: Int): Long {
        if (durationMs <= 0) return 0L
        return (durationMs.toLong() * SAMPLE_RATE + 500L) / 1000L
    }

    /** 音符首尾的线性增益：0 → 1 → 0；fade 为 0 时恒为 1（纯方波）。 */
    private fun edgeGain(written: Long, total: Long, fade: Long): Double {
        if (fade <= 0L) return 1.0
        val rampIn = written.toDouble() / fade.toDouble()
        val rampOut = (total - 1L - written).toDouble() / fade.toDouble()
        return minOf(1.0, minOf(rampIn, rampOut)).coerceAtLeast(0.0)
    }

    /**
     * 等待播放头追上已写入帧数（有上限），保证最后一块缓冲真的播出来。
     * stop() 取消令牌后立即返回。
     */
    private fun awaitDrain(track: AudioTrack, token: PlaybackSession, frames: Long) {
        if (frames <= 0L) return
        val startMs = SystemClock.elapsedRealtime()
        while (!token.stopRequested) {
            val head = try {
                // 播放头是 32 位无符号帧数，这里按无符号解释
                track.playbackHeadPosition.toLong() and 0xFFFF_FFFFL
            } catch (_: Throwable) {
                return
            }
            if (head >= frames) return
            if (SystemClock.elapsedRealtime() - startMs >= DRAIN_TIMEOUT_MS) return
            try {
                Thread.sleep(5L)
            } catch (_: InterruptedException) {
                return
            }
        }
    }

    /**
     * 释放一个 AudioTrack：pause → flush → stop → release，每一步都单独容错；
     * 同一实例只会被真正释放一次（stop() 与播放线程可能并发收尾）。
     */
    private fun releaseHolder(target: TrackHolder?) {
        if (target == null) return
        val releaseNow = synchronized(lock) {
            if (target.released) {
                false
            } else {
                target.released = true
                true
            }
        }
        if (!releaseNow) return

        val track = target.track
        try {
            if (track.playState != AudioTrack.PLAYSTATE_STOPPED) track.pause()
        } catch (_: Throwable) {
            // 已释放/未初始化：忽略
        }
        try {
            track.flush()
        } catch (_: Throwable) {
            // 同上
        }
        try {
            track.stop()
        } catch (_: Throwable) {
            // 同上
        }
        try {
            track.release()
        } catch (_: Throwable) {
            // 同上
        }
    }

    /** 一段播放的取消令牌：每次 play 新建，旧线程只认自己的令牌，互不干扰。 */
    private class PlaybackSession {
        @Volatile
        var stopRequested: Boolean = false
    }

    /** AudioTrack 包装：附加“是否已释放”标记，避免重复 release。 */
    private class TrackHolder(val track: AudioTrack) {
        /** 由 [BuzzerPreview.lock] 保护 */
        var released: Boolean = false
    }
}
