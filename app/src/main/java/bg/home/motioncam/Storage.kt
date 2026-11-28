package bg.home.motioncam

import android.content.Context
import android.media.MediaMetadataRetriever
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/** Записите: папка, списък, изтриване на старите. */
class Storage(ctx: Context) {
    val dir: File = File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, "clips").apply { mkdirs() }
    private val durations = ConcurrentHashMap<String, Long>()
    private val nameFormat = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US)

    data class Clip(val name: String, val file: File, val start: Long, val size: Long, val hasThumb: Boolean)

    fun newClipFile(time: Long): File = File(dir, nameFormat.format(Date(time)) + ".mp4")

    fun thumbFor(mp4: File): File = File(mp4.parentFile, mp4.nameWithoutExtension + ".jpg")

    /** Името е от вида 2026-11-28_13-05-22.mp4 или .jpg. Всичко друго се отказва. */
    fun resolve(name: String): File? {
        if (!NAME.matches(name)) return null
        val f = File(dir, name)
        return if (f.isFile) f else null
    }

    fun clips(): List<Clip> {
        val files = dir.listFiles() ?: return emptyList()
        return files.filter { it.isFile && it.name.endsWith(".mp4") && it.length() > 0 }
            .mapNotNull { f ->
                val start = try { nameFormat.parse(f.nameWithoutExtension)?.time } catch (e: Exception) { null } ?: f.lastModified()
                Clip(f.name, f, start, f.length(), thumbFor(f).isFile)
            }
            .sortedByDescending { it.start }
    }

    /** Продължителност в милисекунди (0, ако клипът още се записва или е повреден). */
    fun durationMs(c: Clip, recordingName: String?): Long {
        if (c.name == recordingName) return 0
        val key = c.name + ":" + c.size
        durations[key]?.let { return it }
        val d = try {
            val r = MediaMetadataRetriever()
            try {
                r.setDataSource(c.file.absolutePath)
                r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            } finally {
                r.release()
            }
        } catch (e: Exception) {
            0L
        }
        durations[key] = d
        return d
    }

    fun delete(name: String): Boolean {
        val f = resolve(name) ?: return false
        if (!f.name.endsWith(".mp4")) return false
        thumbFor(f).delete()
        return f.delete()
    }

    fun freeBytes(): Long = dir.usableSpace

    fun usedBytes(): Long = dir.listFiles()?.sumOf { it.length() } ?: 0L

    /** Трие записите, по-стари от keepDays, и най-старите, ако мястото падне под 1 GB. */
    fun cleanup(keepDays: Int, recordingName: String?) {
        val limit = System.currentTimeMillis() - keepDays * 24L * 3600_000L
        val all = clips()
        for (c in all) {
            if (c.name != recordingName && c.start < limit) {
                Log.i(TAG, "Изтривам стар запис ${c.name}")
                delete(c.name)
            }
        }
        val left = clips().sortedBy { it.start }.filter { it.name != recordingName }.toMutableList()
        while (freeBytes() < MIN_FREE && left.isNotEmpty()) {
            val c = left.removeAt(0)
            Log.i(TAG, "Малко място, изтривам ${c.name}")
            delete(c.name)
        }
        // Миниатюри без клип
        dir.listFiles()?.filter { it.name.endsWith(".jpg") && !File(dir, it.nameWithoutExtension + ".mp4").exists() }
            ?.forEach { it.delete() }
    }

    companion object {
        private const val TAG = "Storage"
        const val MIN_FREE = 1024L * 1024 * 1024
        val NAME = Regex("""\d{4}-\d{2}-\d{2}_\d{2}-\d{2}-\d{2}\.(mp4|jpg)""")
    }
}
