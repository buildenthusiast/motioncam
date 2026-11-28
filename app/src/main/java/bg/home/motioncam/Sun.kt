package bg.home.motioncam

import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.roundToLong
import kotlin.math.sin

/** Изгрев и залез по формулата на NOAA (точност няколко минути). */
object Sun {
    private fun rad(d: Double) = Math.toRadians(d)
    private fun deg(r: Double) = Math.toDegrees(r)

    /** @return (изгрев, залез) в милисекунди за деня, в който е timeMs, или null при полярен ден/нощ. */
    fun times(timeMs: Long, lat: Double, lon: Double): Pair<Long, Long>? {
        val jd = timeMs / 86_400_000.0 + 2440587.5
        val n = (jd - 2451545.0 + 0.0008).roundToLong().toDouble()
        val jStar = n - lon / 360.0
        val m = (357.5291 + 0.98560028 * jStar).mod(360.0)
        val c = 1.9148 * sin(rad(m)) + 0.02 * sin(rad(2 * m)) + 0.0003 * sin(rad(3 * m))
        val lambda = (m + c + 180 + 102.9372).mod(360.0)
        val jTransit = 2451545.0 + jStar + 0.0053 * sin(rad(m)) - 0.0069 * sin(rad(2 * lambda))
        val decl = asin(sin(rad(lambda)) * sin(rad(23.4397)))
        val cosW = (sin(rad(-0.833)) - sin(rad(lat)) * sin(decl)) / (cos(rad(lat)) * cos(decl))
        if (cosW < -1 || cosW > 1) return null
        val w = deg(acos(cosW))
        val rise = jTransit - w / 360.0
        val set = jTransit + w / 360.0
        fun toMs(j: Double) = ((j - 2440587.5) * 86_400_000.0).roundToLong()
        return toMs(rise) to toMs(set)
    }

    /** Нощ е от 15 мин след залез до 15 мин преди изгрев. */
    fun isNight(timeMs: Long, lat: Double, lon: Double): Boolean {
        val t = times(timeMs, lat, lon) ?: return false
        val margin = 15 * 60_000L
        return timeMs > t.second + margin || timeMs < t.first - margin
    }
}
