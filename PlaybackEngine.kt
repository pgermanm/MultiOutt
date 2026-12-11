package com.multiout.live

import android.content.Context
import android.media.*
import android.net.Uri
import android.os.Handler
import android.os.Looper
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Los tracks que van al MISMO dispositivo se decodifican y mezclan por software en UN solo
 * AudioTrack multicanal (sincronía de muestra exacta). Se crea un AudioTrack por dispositivo
 * distinto; esos grupos arrancan juntos tras pre-llenar buffers.
 */
class PlaybackEngine(private val ctx: Context) {
    enum class State { IDLE, PLAYING, PAUSED }
    class Source(val uri: Uri, val route: Route)

    private val main = Handler(Looper.getMainLooper())
    private var groups: List<Group> = emptyList()
    private var session = 0
    @Volatile var state = State.IDLE; private set
    var onFinished: (() -> Unit)? = null
    var onError: ((String) -> Unit)? = null

    fun play(sources: List<Source>) {
        stop()
        if (sources.isEmpty()) return
        val gen = ++session
        val byDev = sources.groupBy { it.route.device?.id ?: -1 }
        val latch = CountDownLatch(byDev.size)
        val remaining = AtomicInteger(byDev.size)
        state = State.PLAYING
        groups = byDev.values.map { Group(it.first().route.device, it, latch, gen, remaining) }
        groups.forEach { it.start() }
    }

    fun pause() { if (state == State.PLAYING) { state = State.PAUSED; groups.forEach { it.pauseTrack() } } }
    fun resume() { if (state == State.PAUSED) { state = State.PLAYING; groups.forEach { it.resumeTrack() } } }
    fun stop() {
        session++
        state = State.IDLE
        groups.forEach { it.halt() }
        groups = emptyList()
    }
    fun positionMs(): Long = groups.maxOfOrNull { it.positionMs() } ?: 0L

    // ---------------------------------------------------------------- decodificación de un archivo
    private class SourceStream(private val ctx: Context, val uri: Uri, private val isHalted: () -> Boolean) {
        private val extractor = MediaExtractor()
        private var codec: MediaCodec? = null
        private val info = MediaCodec.BufferInfo()
        private var inputDone = false
        private var outputDone = false
        private var formatKnown = false
        var rate = 44100; private set
        var ch = 1; private set
        private var chunk = ShortArray(0)
        private var chunkPos = 0
        private var chunkLen = 0
        private val cur = ShortArray(2)
        private val nxt = ShortArray(2)
        private var hasCur = false
        private var hasNxt = false
        private var phase = 0.0
        var ratio = 1.0
        var a = 0; var b = 0
        val done get() = !hasCur

        fun open() {
            extractor.setDataSource(ctx, uri, null)
            val idx = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: error("El archivo no contiene audio")
            extractor.selectTrack(idx)
            val fmt = extractor.getTrackFormat(idx)
            codec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME)!!).also {
                it.configure(fmt, null, null, 0); it.start()
            }
            hasCur = pullFrame(cur)
            if (!hasCur) error("Archivo vacío")
            hasNxt = pullFrame(nxt)
        }

        fun release() {
            try { codec?.stop() } catch (_: Exception) {}
            try { codec?.release() } catch (_: Exception) {}
            try { extractor.release() } catch (_: Exception) {}
        }

        /** Produce un frame (a, b) al sample rate del grupo, con interpolación lineal si hace falta. */
        fun next() {
            if (!hasCur) { a = 0; b = 0; return }
            if (hasNxt) {
                a = (cur[0] + (nxt[0] - cur[0]) * phase).toInt()
                b = (cur[1] + (nxt[1] - cur[1]) * phase).toInt()
            } else { a = cur[0].toInt(); b = cur[1].toInt() }
            phase += ratio
            while (phase >= 1.0 && hasCur) {
                phase -= 1.0
                cur[0] = nxt[0]; cur[1] = nxt[1]
                hasCur = hasNxt
                hasNxt = if (hasCur) pullFrame(nxt) else false
            }
        }

        private fun pullFrame(dst: ShortArray): Boolean {
            while (chunkPos + ch > chunkLen) { if (!decodeChunk()) return false }
            dst[0] = chunk[chunkPos]
            dst[1] = if (ch == 2) chunk[chunkPos + 1] else chunk[chunkPos]
            chunkPos += ch
            return true
        }

        private fun decodeChunk(): Boolean {
            val c = codec ?: return false
            while (!outputDone && !isHalted()) {
                if (!inputDone) {
                    val i = c.dequeueInputBuffer(10_000)
                    if (i >= 0) {
                        val buf = c.getInputBuffer(i)!!
                        val n = extractor.readSampleData(buf, 0)
                        if (n < 0) { c.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inputDone = true }
                        else { c.queueInputBuffer(i, 0, n, extractor.sampleTime, 0); extractor.advance() }
                    }
                }
                val o = c.dequeueOutputBuffer(info, 10_000)
                if (o >= 0) {
                    var got = false
                    if (info.size > 0) {
                        if (!formatKnown) {
                            val of = c.outputFormat
                            rate = of.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                            ch = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceIn(1, 2)
                            formatKnown = true
                        }
                        val ob = c.getOutputBuffer(o)!!
                        ob.position(info.offset); ob.limit(info.offset + info.size)
                        val n = info.size / 2
                        if (chunk.size < n) chunk = ShortArray(n)
                        ob.order(ByteOrder.nativeOrder()).asShortBuffer().get(chunk, 0, n)
                        chunkPos = 0; chunkLen = n; got = true
                    }
                    c.releaseOutputBuffer(o, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                    if (got) return true
                }
            }
            return false
        }
    }

    // ---------------------------------------------------------------- un grupo = un dispositivo = un AudioTrack
    private class Item(val s: SourceStream, val route: Route)
    private class Layout(val outCh: Int, val mask: Int?, val dstA: IntArray, val dstB: IntArray)

    private fun buildTrack(sr: Int, l: Layout, dev: AudioDeviceInfo?): AudioTrack {
        val fb = AudioFormat.Builder().setSampleRate(sr).setEncoding(AudioFormat.ENCODING_PCM_16BIT)
        if (l.mask != null) fb.setChannelIndexMask(l.mask) else fb.setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
        val frame = l.outCh * 2
        var bytes = maxOf((sr * frame * 0.3).toInt(), frame * 4096)
        bytes -= bytes % frame
        val t = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
            .setAudioFormat(fb.build())
            .setBufferSizeInBytes(bytes)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        if (t.state != AudioTrack.STATE_INITIALIZED) { t.release(); throw IllegalStateException("AudioTrack no inicializó") }
        if (dev != null) t.setPreferredDevice(dev)
        return t
    }

    private inner class Group(
        val device: AudioDeviceInfo?, val srcs: List<Source>,
        val latch: CountDownLatch, val gen: Int, val remaining: AtomicInteger
    ) : Thread("audio-group") {
        @Volatile var track: AudioTrack? = null
        @Volatile var halted = false
        @Volatile var started = false
        @Volatile var rate = 44100
        private var counted = false
        private var framesWritten = 0L

        fun positionMs(): Long = try {
            val t = track
            if (t == null || !started) 0L else (t.playbackHeadPosition.toLong() and 0xFFFFFFFFL) * 1000 / rate
        } catch (e: Exception) { 0L }

        fun pauseTrack() { try { track?.pause() } catch (_: Exception) {} }
        fun resumeTrack() { try { if (started) track?.play() } catch (_: Exception) {} }
        fun halt() { halted = true; try { track?.pause(); track?.flush() } catch (_: Exception) {} }

        private fun rendezvous() {
            if (started) return
            if (!counted) { counted = true; latch.countDown() }
            latch.await(5, TimeUnit.SECONDS)
            if (!halted && state != State.PAUSED) track?.play()
            started = true
        }

        private fun layout(items: List<Item>, index: Boolean): Layout {
            if (!index) return Layout(2, null, IntArray(items.size) { 0 }, IntArray(items.size) { 1 })
            val used = sortedSetOf<Int>()
            items.forEach { for (i in 0 until it.s.ch) used += it.route.channel + i }
            var m = 0
            used.forEach { m = m or (1 shl it) }
            val pos = used.toList()
            return Layout(pos.size, m,
                IntArray(items.size) { pos.indexOf(items[it].route.channel) },
                IntArray(items.size) { if (items[it].s.ch == 2) pos.indexOf(items[it].route.channel + 1) else -1 })
        }

        override fun run() {
            val items = mutableListOf<Item>()
            try {
                for (s in srcs) {
                    val st = SourceStream(ctx, s.uri) { halted }
                    try { st.open(); items += Item(st, s.route) }
                    catch (e: Exception) { st.release(); main.post { onError?.invoke("${s.uri.lastPathSegment}: ${e.message}") } }
                }
                if (items.isEmpty() || halted) return
                rate = items.maxOf { it.s.rate }
                items.forEach { it.s.ratio = it.s.rate.toDouble() / rate }

                val dev = device
                val canIndex = dev != null && AudioRouting.isUsb(dev) && items.all {
                    it.route.channel + it.s.ch <= AudioRouting.maxChannels(dev) && it.route.channel + it.s.ch <= 32
                }
                var lay = layout(items, canIndex)
                val t = try { buildTrack(rate, lay, dev) }
                catch (e: Exception) {
                    if (!canIndex) throw e
                    lay = layout(items, false); buildTrack(rate, lay, dev)
                }
                track = t

                val outCh = lay.outCh
                val block = rate / 50
                val buf = ShortArray(block * outCh)
                val acc = IntArray(outCh)
                val prefill = t.bufferSizeInFrames / 2L
                var finished = false
                while (!halted && !finished) {
                    var n = 0
                    while (n < block) {
                        if (items.all { it.s.done }) { finished = true; break }
                        acc.fill(0)
                        for (i in items.indices) {
                            val s = items[i].s
                            s.next()
                            if (lay.dstA[i] >= 0) acc[lay.dstA[i]] += s.a
                            if (lay.dstB[i] >= 0) acc[lay.dstB[i]] += s.b
                        }
                        for (c in 0 until outCh) buf[n * outCh + c] = acc[c].coerceIn(-32768, 32767).toShort()
                        n++
                    }
                    var off = 0
                    val total = n * outCh
                    while (off < total && !halted) {
                        val w = t.write(buf, off, total - off)
                        if (w < 0) error("Error de escritura de audio ($w)")
                        off += w
                    }
                    framesWritten += n
                    if (!started && framesWritten >= prefill) rendezvous()
                }
                if (!halted) {
                    rendezvous()
                    while (!halted && (t.playbackHeadPosition.toLong() and 0xFFFFFFFFL) < framesWritten) sleep(20)
                }
            } catch (e: Exception) {
                if (!halted) main.post { onError?.invoke(e.message ?: "Error de audio") }
            } finally {
                if (!counted) { counted = true; latch.countDown() }
                items.forEach { it.s.release() }
                try { track?.pause(); track?.release() } catch (_: Exception) {}
                track = null
                if (remaining.decrementAndGet() == 0 && !halted) {
                    main.post { if (gen == session) { state = State.IDLE; groups = emptyList(); onFinished?.invoke() } }
                }
            }
        }
    }
}
