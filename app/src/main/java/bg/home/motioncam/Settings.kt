package bg.home.motioncam

import android.content.Context
import android.content.SharedPreferences

/** Настройките на приложението. Сменят се от телефона или от уеб страницата. */
class Settings(ctx: Context) {
    private val p: SharedPreferences = ctx.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE)

    /** Чувствителност 1 (най-малка) до 10 (най-голяма). */
    var sensitivity: Int
        get() = p.getInt("sensitivity", 6).coerceIn(1, 10)
        set(v) = p.edit().putInt("sensitivity", v.coerceIn(1, 10)).apply()

    /** Завъртане на картината в градуси: 0, 90, 180, 270. */
    var rotation: Int
        get() = p.getInt("rotation", 0)
        set(v) = p.edit().putInt("rotation", ((v / 90) * 90).mod(360)).apply()

    /** Колко дни се пазят записите. */
    var keepDays: Int
        get() = p.getInt("keepDays", 7).coerceIn(1, 60)
        set(v) = p.edit().putInt("keepDays", v.coerceIn(1, 60)).apply()

    /** Колко секунди след последното движение продължава записът. */
    var tailSeconds: Int
        get() = p.getInt("tailSeconds", 10).coerceIn(3, 120)
        set(v) = p.edit().putInt("tailSeconds", v.coerceIn(3, 120)).apply()

    /** Висока резолюция (1920x1080) вместо 1280x720. */
    var fullHd: Boolean
        get() = p.getBoolean("fullHd", false)
        set(v) = p.edit().putBoolean("fullHd", v).apply()

    /** Нощен режим: "auto" (по залез и изгрев), "day" (винаги ден), "night" (винаги нощ). */
    var nightMode: String
        get() = p.getString("nightMode", "auto")!!.let { if (it in listOf("auto", "day", "night")) it else "auto" }
        set(v) = p.edit().putString("nightMode", v).apply()

    /** Нощем картината е черно-бяла (по-малко шум и по-малки файлове). */
    var nightMono: Boolean
        get() = p.getBoolean("nightMono", true)
        set(v) = p.edit().putBoolean("nightMono", v).apply()

    /** Нощем свети фенерчето на телефона. */
    var nightTorch: Boolean
        get() = p.getBoolean("nightTorch", false)
        set(v) = p.edit().putBoolean("nightTorch", v).apply()

    /** Място за изгрева и залеза (по подразбиране София). */
    var latitude: Double
        get() = p.getFloat("lat", 42.70f).toDouble()
        set(v) = p.edit().putFloat("lat", v.toFloat()).apply()
    var longitude: Double
        get() = p.getFloat("lon", 23.32f).toDouble()
        set(v) = p.edit().putFloat("lon", v.toFloat()).apply()

    fun isNightNow(): Boolean = when (nightMode) {
        "day" -> false
        "night" -> true
        else -> Sun.isNight(System.currentTimeMillis(), latitude, longitude)
    }

    /** Записът е включен (за пускане след рестарт на телефона и след обновяване). */
    var running: Boolean
        get() = p.getBoolean("running", false)
        set(v) = p.edit().putBoolean("running", v).apply()

    var lastUpdateCheck: Long
        get() = p.getLong("lastUpdateCheck", 0)
        set(v) = p.edit().putLong("lastUpdateCheck", v).apply()

    companion object {
        const val HTTP_PORT = 8080
        const val DISCOVERY_PORT = 8089
    }
}
