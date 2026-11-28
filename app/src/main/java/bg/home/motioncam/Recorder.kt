package bg.home.motioncam

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.util.Log
import android.view.Surface
import java.io.File
import java.nio.ByteBuffer
import java.util.ArrayDeque

/**
 * Видеокодерът работи постоянно (камерата рисува в inputSurface). Последните
 * няколко секунди кодирано видео се пазят в паметта, така че при движение
 * клипът започва малко ПРЕДИ движението. Файл се пише само докато recordUntilMs
 * е в бъдещето.
 */
class Recorder(
    width: Int,
    height: Int,
    bitrate: Int,
    private val storage: Storage,
    private val rotation: () -> Int,
    private val onClipStarted: (File) -> Unit,
    private val onClipFinished: (File) -> Unit,
) {
    private class Frame(val data: ByteArray, val ptsUs: Long, val key: Boolean)

    private val encoder: MediaCodec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
    val inputSurface: Surface
    private val thread: Thread
    @Volatile private var running = true

    /** До кога да се записва (System.currentTimeMillis). Сменя се от засичането на движение. */
    @Volatile var recordUntilMs = 0L

    /** Името на файла, който се пише в момента, или null. */
    @Volatile var currentName: String? = null
        private set

    private var outFormat: MediaFormat? = null
    private val preroll = ArrayDeque<Frame>()
    private var muxer: MediaMuxer? = null
    private var muxFile: File? = null
    private var track = -1
    private var clipStartPts = 0L
    private var lastWrittenPts = Long.MIN_VALUE
    private val info = MediaCodec.BufferInfo()

    init {
        val f = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height)
        f.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
        f.setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
        f.setInteger(MediaFormat.KEY_FRAME_RATE, 30)
        f.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        // Ако камерата спре да праща кадри (тъмно, без промяна), кодерът пак да вади кадри.
        f.setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 1_000_000L)
        encoder.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        inputSurface = encoder.createInputSurface()
        encoder.start()
        thread = Thread({ loop() }, "encoder").apply { start() }
    }

    private fun loop() {
        while (running) {
            val idx = try {
                encoder.dequeueOutputBuffer(info, 20_000)
            } catch (e: IllegalStateException) {
                Log.e(TAG, "Кодерът спря", e)
                break
            }
            if (idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                outFormat = encoder.outputFormat
                continue
            }
            if (idx < 0) {
                if (muxer != null && !wanted()) finishClip()
                continue
            }
            val buf = encoder.getOutputBuffer(idx)
            val isConfig = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
            if (buf != null && !isConfig && info.size > 0) {
                val data = ByteArray(info.size)
                buf.position(info.offset)
                buf.limit(info.offset + info.size)
                buf.get(data)
                val frame = Frame(data, info.presentationTimeUs, info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0)
                try {
                    onFrame(frame)
                } catch (e: Exception) {
                    Log.e(TAG, "Грешка при запис", e)
                    abortClip()
                }
            }
            encoder.releaseOutputBuffer(idx, false)
        }
        finishClip()
    }

    private fun wanted() = System.currentTimeMillis() < recordUntilMs

    private fun onFrame(f: Frame) {
        addToPreroll(f)
        val want = wanted()
        if (muxer != null) {
            if (!want) {
                finishClip()
                return
            }
            // Твърде дълъг клип: започва нов от следващия ключов кадър.
            if (f.key && f.ptsUs - clipStartPts > MAX_CLIP_US) {
                finishClip()
                startClip(listOf(f))
                return
            }
            write(f)
        } else if (want && outFormat != null) {
            startClip(preroll.toList())
        }
    }

    private fun addToPreroll(f: Frame) {
        if (preroll.isEmpty() && !f.key) return
        preroll.addLast(f)
        // Пазим от последния ключов кадър, който е поне PREROLL_US назад.
        while (true) {
            val it = preroll.iterator()
            it.next() // първият е ключов
            var secondKey: Frame? = null
            while (it.hasNext()) {
                val x = it.next()
                if (x.key) { secondKey = x; break }
            }
            if (secondKey == null || secondKey.ptsUs > f.ptsUs - PREROLL_US) break
            while (preroll.first() !== secondKey) preroll.removeFirst()
        }
    }

    private fun startClip(frames: List<Frame>) {
        val first = frames.indexOfFirst { it.key }
        if (first < 0) return
        val format = outFormat ?: return
        val file = storage.newClipFile(System.currentTimeMillis() - (frames.last().ptsUs - frames[first].ptsUs) / 1000)
        val m = MediaMuxer(file.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        m.setOrientationHint(rotation())
        track = m.addTrack(format)
        m.start()
        muxer = m
        muxFile = file
        currentName = file.name
        clipStartPts = frames[first].ptsUs
        lastWrittenPts = Long.MIN_VALUE
        for (i in first until frames.size) write(frames[i])
        Log.i(TAG, "Започна запис ${file.name}")
        try { onClipStarted(file) } catch (e: Exception) { Log.w(TAG, "onClipStarted", e) }
    }

    private fun write(f: Frame) {
        val m = muxer ?: return
        if (f.ptsUs <= lastWrittenPts) return
        val bi = MediaCodec.BufferInfo()
        bi.set(0, f.data.size, f.ptsUs, if (f.key) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
        m.writeSampleData(track, ByteBuffer.wrap(f.data), bi)
        lastWrittenPts = f.ptsUs
    }

    private fun finishClip() {
        val m = muxer ?: return
        val file = muxFile
        muxer = null
        muxFile = null
        currentName = null
        var ok = true
        try {
            m.stop()
        } catch (e: Exception) {
            Log.w(TAG, "Muxer stop", e)
            ok = false
        }
        try { m.release() } catch (_: Exception) {}
        if (file != null) {
            if (ok) {
                Log.i(TAG, "Край на записа ${file.name}")
                try { onClipFinished(file) } catch (e: Exception) { Log.w(TAG, "onClipFinished", e) }
            } else {
                file.delete()
                storage.thumbFor(file).delete()
            }
        }
    }

    private fun abortClip() {
        try { finishClip() } catch (_: Exception) {}
    }

    fun release() {
        running = false
        try { thread.join(2000) } catch (_: InterruptedException) {}
        try { encoder.stop() } catch (_: Exception) {}
        try { encoder.release() } catch (_: Exception) {}
        try { inputSurface.release() } catch (_: Exception) {}
    }

    companion object {
        private const val TAG = "Recorder"
        const val PREROLL_US = 3_000_000L
        const val MAX_CLIP_US = 5 * 60 * 1_000_000L
    }
}
