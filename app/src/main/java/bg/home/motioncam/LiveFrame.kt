package bg.home.motioncam

import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.YuvImage
import android.media.Image
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicInteger

/** Последният JPEG кадър за живото видео и миниатюрите. */
object LiveFrame {
    private val lock = Object()
    @Volatile var jpeg: ByteArray? = null
        private set
    @Volatile var seq = 0L
        private set
    @Volatile var time = 0L
        private set

    /** Колко браузъра гледат живо в момента. */
    val viewers = AtomicInteger(0)

    fun publish(data: ByteArray) {
        synchronized(lock) {
            jpeg = data
            seq++
            time = System.currentTimeMillis()
            lock.notifyAll()
        }
    }

    /** Чака кадър, по-нов от lastSeq. Връща null при изтекло време. */
    fun waitNext(lastSeq: Long, timeoutMs: Long): Pair<Long, ByteArray>? {
        synchronized(lock) {
            val end = System.currentTimeMillis() + timeoutMs
            while (seq <= lastSeq) {
                val left = end - System.currentTimeMillis()
                if (left <= 0) return null
                lock.wait(left)
            }
            val j = jpeg ?: return null
            return seq to j
        }
    }

    fun clear() {
        synchronized(lock) {
            jpeg = null
            lock.notifyAll()
        }
    }

    /** YUV_420_888 -> NV21 -> JPEG. */
    fun toJpeg(image: Image, quality: Int): ByteArray {
        val w = image.width
        val h = image.height
        val nv21 = ByteArray(w * h * 3 / 2)
        val yp = image.planes[0]
        val yb = yp.buffer
        val yRow = yp.rowStride
        val yPix = yp.pixelStride
        var o = 0
        if (yPix == 1 && yRow == w) {
            yb.position(0)
            yb.get(nv21, 0, w * h)
            o = w * h
        } else {
            val row = ByteArray(yRow)
            for (r in 0 until h) {
                yb.position(r * yRow)
                val len = minOf(yRow, yb.remaining())
                yb.get(row, 0, len)
                for (c in 0 until w) nv21[o++] = row[c * yPix]
            }
        }
        val u = image.planes[1]
        val v = image.planes[2]
        val ub = u.buffer
        val vb = v.buffer
        val uvRow = u.rowStride
        val uvPix = u.pixelStride
        val ulim = ub.limit()
        val vlim = vb.limit()
        for (r in 0 until h / 2) {
            for (c in 0 until w / 2) {
                val i = r * uvRow + c * uvPix
                nv21[o++] = if (i < vlim) vb.get(i) else 0
                nv21[o++] = if (i < ulim) ub.get(i) else 0
            }
        }
        val out = ByteArrayOutputStream(w * h / 4)
        YuvImage(nv21, ImageFormat.NV21, w, h, null).compressToJpeg(Rect(0, 0, w, h), quality, out)
        return out.toByteArray()
    }
}
