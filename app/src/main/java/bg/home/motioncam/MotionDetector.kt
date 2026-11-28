package bg.home.motioncam

import java.nio.ByteBuffer
import kotlin.math.abs

/**
 * Просто засичане на движение: картината (яркостта) се смалява до мрежа GW x GH,
 * всяко квадратче е средната яркост в него. Сравнява се с предишния кадър и
 * се броят квадратчетата, които са се сменили видимо.
 */
class MotionDetector {
    private var prev: IntArray? = null
    private var hits = 0

    /** Последният дял сменени квадратчета (0..1), за показване. */
    @Volatile var lastLevel = 0f
        private set

    fun reset() {
        prev = null
        hits = 0
    }

    /**
     * @return true, ако има движение в този кадър (два поредни кадъра над прага).
     */
    fun process(y: ByteBuffer, rowStride: Int, pixelStride: Int, width: Int, height: Int, sensitivity: Int, night: Boolean = false): Boolean {
        val grid = IntArray(GW * GH)
        val cw = width / GW
        val ch = height / GH
        if (cw < 2 || ch < 2) return false
        // Във всяко квадратче се взимат 4x4 точки - достатъчно и бързо.
        val sx = maxOf(1, cw / 4)
        val sy = maxOf(1, ch / 4)
        val limit = y.limit()
        for (gy in 0 until GH) {
            for (gx in 0 until GW) {
                var sum = 0
                var n = 0
                var py = gy * ch
                val yEnd = py + ch
                while (py < yEnd) {
                    var px = gx * cw
                    val xEnd = px + cw
                    val row = py * rowStride
                    while (px < xEnd) {
                        val idx = row + px * pixelStride
                        if (idx < limit) {
                            sum += y.get(idx).toInt() and 0xFF
                            n++
                        }
                        px += sx
                    }
                    py += sy
                }
                grid[gy * GW + gx] = if (n > 0) sum / n else 0
            }
        }
        val p = prev
        prev = grid
        if (p == null) return false

        // Изваждаме общата смяна на яркостта (облак, автоматична експонация).
        var mean = 0
        for (i in grid.indices) mean += grid[i] - p[i]
        mean /= grid.size

        // Колкото по-висока чувствителност, толкова по-малък праг.
        // Нощем картината шуми повече, затова прагът е по-висок.
        val pixelThreshold = 34 - sensitivity * 2 + if (night) 8 else 0   // 32 .. 14 (нощем 40 .. 22)
        var changed = 0
        for (i in grid.indices) {
            if (abs(grid[i] - p[i] - mean) > pixelThreshold) changed++
        }
        val level = changed.toFloat() / grid.size
        lastLevel = level
        val areaThreshold = AREA[sensitivity.coerceIn(1, 10) - 1]
        // Ако се е сменила почти цялата картина, е светнала/угаснала лампа, не движение.
        val moving = level >= areaThreshold && level < 0.85f
        hits = if (moving) hits + 1 else 0
        return hits >= if (night) 3 else 2
    }

    companion object {
        const val GW = 64
        const val GH = 36
        /** Дял от картината, който трябва да се смени, по чувствителност 1..10. */
        private val AREA = floatArrayOf(0.12f, 0.09f, 0.07f, 0.05f, 0.04f, 0.03f, 0.022f, 0.015f, 0.01f, 0.006f)
    }
}
