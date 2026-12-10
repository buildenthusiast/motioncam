package bg.home.motioncam

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings as AndroidSettings
import android.text.format.Formatter
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import kotlin.concurrent.thread

class MainActivity : Activity() {
    private lateinit var settings: Settings
    private val ui = Handler(Looper.getMainLooper())
    private lateinit var statusView: TextView
    private lateinit var addressView: TextView
    private lateinit var startButton: Button
    private lateinit var preview: ImageView
    private lateinit var root: FrameLayout
    private var dimView: View? = null
    private var lastSeq = -1L
    // Един bitmap за прегледа, в който се декодира всеки нов кадър (без нов bitmap на всеки 300 ms).
    private var previewBitmap: Bitmap? = null
    private var watching = false

    private val tick = object : Runnable {
        override fun run() {
            refresh()
            ui.postDelayed(this, 300)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settings = Settings(this)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        buildUi()
        askPermissions()
        handleIntent(intent)
        checkUpdate(manual = false)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(i: Intent?) {
        if (i?.getBooleanExtra(EXTRA_AUTOSTART, false) == true) {
            getSystemService(android.app.NotificationManager::class.java).cancel(BootReceiver.BOOT_NOTIF_ID)
        }
        if (i?.getBooleanExtra(EXTRA_AUTOSTART, false) == true && hasCamera()) {
            CameraService.start(this)
            // След рестарт: пуска записа и се скрива.
            ui.postDelayed({ moveTaskToBack(true) }, 4000)
        }
        if (i?.getBooleanExtra(EXTRA_UPDATE, false) == true) checkUpdate(manual = true)
    }

    override fun onResume() {
        super.onResume()
        if (!watching) {
            LiveFrame.viewers.incrementAndGet()
            watching = true
        }
        ui.post(tick)
        // Ако е било включено (напр. след обновяване), пускаме отново.
        if (settings.running && CameraService.instance == null && hasCamera()) CameraService.start(this)
    }

    override fun onPause() {
        super.onPause()
        ui.removeCallbacks(tick)
        if (watching) {
            LiveFrame.viewers.decrementAndGet()
            watching = false
        }
    }

    private fun hasCamera() = checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    private fun askPermissions() {
        val need = mutableListOf<String>()
        if (!hasCamera()) need += Manifest.permission.CAMERA
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            need += Manifest.permission.POST_NOTIFICATIONS
        }
        if (need.isNotEmpty()) requestPermissions(need.toTypedArray(), 1)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (!hasCamera()) Toast.makeText(this, "Без достъп до камерата приложението не може да записва", Toast.LENGTH_LONG).show()
    }

    // ---------- Екран ----------

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun label(text: String, size: Float = 15f, bold: Boolean = false, color: Int = Color.rgb(229, 231, 235)) = TextView(this).apply {
        this.text = text
        textSize = size
        setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
        setPadding(0, dp(6), 0, dp(2))
    }

    private fun button(text: String, onClick: () -> Unit) = Button(this).apply {
        this.text = text
        isAllCaps = false
        setOnClickListener { onClick() }
    }

    private fun buildUi() {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(24))
        }
        col.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(label("BE ", 22f, bold = true, color = BRAND))
            addView(label("WATCH", 22f, bold = true, color = ACCENT))
            addView(label("  ${BuildConfig.VERSION_NAME}", 13f, color = Color.rgb(156, 163, 175)))
        })

        preview = ImageView(this).apply {
            setBackgroundColor(Color.BLACK)
            scaleType = ImageView.ScaleType.FIT_CENTER
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(220)).apply { topMargin = dp(8) }
        }
        col.addView(preview)

        statusView = label("", 15f)
        col.addView(statusView)
        addressView = label("", 17f, bold = true, color = ACCENT)
        col.addView(addressView)

        startButton = button("Включи") {
            if (CameraService.instance != null) {
                CameraService.stop(this)
            } else {
                if (!hasCamera()) { askPermissions(); return@button }
                CameraService.start(this)
            }
            ui.postDelayed({ refresh() }, 300)
        }
        col.addView(startButton)

        // Чувствителност
        val sensLabel = label("Чувствителност: ${settings.sensitivity}")
        col.addView(sensLabel)
        col.addView(SeekBar(this).apply {
            max = 9
            progress = settings.sensitivity - 1
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                    sensLabel.text = "Чувствителност: ${p + 1}"
                    if (fromUser) apply(mapOf("sensitivity" to (p + 1).toString()))
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        })

        col.addView(label("Завъртане на картината"))
        col.addView(spinner(listOf("0°", "90°", "180°", "270°"), settings.rotation / 90) { i ->
            apply(mapOf("rotation" to (i * 90).toString()))
        })

        val days = listOf(1, 2, 3, 5, 7, 10, 14, 30)
        col.addView(label("Пази записите (дни)"))
        col.addView(spinner(days.map { "$it" }, days.indexOf(settings.keepDays).coerceAtLeast(0)) { i ->
            apply(mapOf("keepDays" to days[i].toString()))
        })

        val tails = listOf(5, 10, 20, 30, 60)
        col.addView(label("Записва още (секунди след движението)"))
        col.addView(spinner(tails.map { "$it" }, tails.indexOf(settings.tailSeconds).coerceAtLeast(1)) { i ->
            apply(mapOf("tailSeconds" to tails[i].toString()))
        })

        val nightModes = listOf("auto", "day", "night")
        col.addView(label("Нощен режим"))
        col.addView(spinner(listOf("Автоматично (по залез и изгрев)", "Винаги дневен", "Винаги нощен"), nightModes.indexOf(settings.nightMode).coerceAtLeast(0)) { i ->
            apply(mapOf("nightMode" to nightModes[i]))
        })
        col.addView(Switch(this).apply {
            text = "Нощем черно-бяло (по-малко шум)"
            setTextColor(Color.rgb(229, 231, 235))
            isChecked = settings.nightMono
            setPadding(0, dp(10), 0, dp(10))
            setOnCheckedChangeListener { _, c -> apply(mapOf("nightMono" to if (c) "1" else "0")) }
        })
        col.addView(Switch(this).apply {
            text = "Нощем свети фенерчето"
            setTextColor(Color.rgb(229, 231, 235))
            isChecked = settings.nightTorch
            setPadding(0, dp(10), 0, dp(10))
            setOnCheckedChangeListener { _, c -> apply(mapOf("nightTorch" to if (c) "1" else "0")) }
        })

        col.addView(Switch(this).apply {
            text = "Full HD (1920x1080, повече място)"
            setTextColor(Color.rgb(229, 231, 235))
            isChecked = settings.fullHd
            setPadding(0, dp(10), 0, dp(10))
            setOnCheckedChangeListener { _, c -> apply(mapOf("fullHd" to if (c) "1" else "0")) }
        })

        col.addView(button("Тъмен екран (докосни, за да светне)") { dim(true) })
        col.addView(button("Изключи пестенето на батерия за приложението") { askBattery() })
        if (BuildConfig.SELF_UPDATE) col.addView(button("Провери за нова версия") { checkUpdate(manual = true) })

        col.addView(label(
            "Съвети: дръж телефона на зарядно и на Wi-Fi. В MIUI: Настройки → Приложения → BE Watch → " +
                "Пестене на батерия → „Без ограничения“ и включи „Автостарт“.",
            13f, color = Color.rgb(156, 163, 175),
        ))

        root = FrameLayout(this)
        root.addView(ScrollView(this).apply { addView(col) })
        // От Android 15 съдържанието минава под системните ленти, затова се добавя отстъп за тях.
        root.setOnApplyWindowInsetsListener { v, insets ->
            if (Build.VERSION.SDK_INT >= 30) {
                val bars = insets.getInsets(android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.displayCutout())
                v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            }
            insets
        }
        setContentView(root)
    }

    private fun spinner(items: List<String>, selected: Int, onPick: (Int) -> Unit): Spinner {
        val s = Spinner(this)
        s.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, items)
        s.setSelection(selected.coerceIn(0, items.size - 1), false)
        s.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) = onPick(pos)
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
        return s
    }

    private fun apply(m: Map<String, String>) {
        val svc = CameraService.instance
        if (svc != null) {
            thread { svc.applySettings(m) }
        } else {
            m["sensitivity"]?.toIntOrNull()?.let { settings.sensitivity = it }
            m["rotation"]?.toIntOrNull()?.let { settings.rotation = it }
            m["keepDays"]?.toIntOrNull()?.let { settings.keepDays = it }
            m["tailSeconds"]?.toIntOrNull()?.let { settings.tailSeconds = it }
            m["fullHd"]?.let { settings.fullHd = it == "1" }
            m["nightMode"]?.let { settings.nightMode = it }
            m["nightMono"]?.let { settings.nightMono = it == "1" }
            m["nightTorch"]?.let { settings.nightTorch = it == "1" }
        }
    }

    private fun dim(on: Boolean) {
        val lp = window.attributes
        if (on) {
            if (dimView != null) return
            val v = View(this).apply {
                setBackgroundColor(Color.BLACK)
                setOnClickListener { dim(false) }
            }
            root.addView(v, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            dimView = v
            lp.screenBrightness = 0.01f
        } else {
            dimView?.let { root.removeView(it) }
            dimView = null
            lp.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        }
        window.attributes = lp
    }

    private fun askBattery() {
        val pm = getSystemService(PowerManager::class.java)
        if (pm.isIgnoringBatteryOptimizations(packageName)) {
            Toast.makeText(this, "Вече е изключено", Toast.LENGTH_SHORT).show()
        } else {
            try {
                startActivity(Intent(AndroidSettings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
            } catch (e: Exception) {
                startActivity(Intent(AndroidSettings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            }
        }
    }

    private fun refresh() {
        val svc = CameraService.instance
        startButton.text = if (svc != null) "Спри наблюдението" else "Включи наблюдението"
        val ip = Net.localIp()
        addressView.text = if (ip != null) "На компютъра отвори: http://$ip:${Settings.HTTP_PORT}" else "Телефонът не е свързан с Wi-Fi"
        if (svc == null) {
            statusView.text = "Изключено"
            preview.setImageDrawable(null)
            return
        }
        try {
            val j = JSONObject(svc.statusJson())
            val rec = !j.isNull("recording")
            val state = when {
                !j.getBoolean("camera") -> "Камерата се включва..."
                rec -> "● ЗАПИСВА"
                j.getBoolean("motion") -> "Движение"
                else -> "Наблюдава"
            } + if (j.getBoolean("night")) " 🌙" else ""
            statusView.text = "$state · записи: ${j.getInt("clips")} (${Formatter.formatShortFileSize(this, j.getLong("usedBytes"))})" +
                " · свободно: ${Formatter.formatShortFileSize(this, j.getLong("freeBytes"))}" +
                " · батерия ${j.getInt("battery")}%" + if (j.getBoolean("charging")) " ⚡" else ""
            statusView.setTextColor(if (rec) Color.rgb(248, 113, 113) else Color.rgb(229, 231, 235))
        } catch (_: Exception) {}
        if (LiveFrame.seq != lastSeq) {
            val jpeg = LiveFrame.jpeg
            if (jpeg != null) {
                lastSeq = LiveFrame.seq
                decodePreview(jpeg)?.let { preview.setImageBitmap(it) }
                preview.rotation = settings.rotation.toFloat()
            }
        }
    }

    /** Декодира кадъра в същия bitmap, ако размерът не се е сменил; иначе прави нов. */
    private fun decodePreview(jpeg: ByteArray): Bitmap? {
        val reuse = previewBitmap
        if (reuse != null) {
            try {
                val opts = BitmapFactory.Options().apply { inMutable = true; inBitmap = reuse }
                BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, opts)?.let { return it }
            } catch (_: IllegalArgumentException) {
                // Размерът е различен (сменена камера/резолюция): падаме към нов bitmap.
            }
        }
        val fresh = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, BitmapFactory.Options().apply { inMutable = true })
        previewBitmap = fresh
        return fresh
    }

    // ---------- Обновяване ----------

    private fun checkUpdate(manual: Boolean) {
        thread {
            val r = try { Updater.latest() } catch (e: Exception) { null }
            ui.post {
                if (isFinishing) return@post
                if (r == null || !Updater.isNewer(r)) {
                    if (manual) Toast.makeText(this, if (r == null) "Няма връзка с GitHub или още няма издание" else "Това е последната версия", Toast.LENGTH_SHORT).show()
                    return@post
                }
                AlertDialog.Builder(this)
                    .setTitle("Нова версия ${r.versionName}")
                    .setMessage(r.notes.ifBlank { "Има нова версия на BE Watch." })
                    .setPositiveButton("Изтегли и инсталирай") { _, _ -> downloadAndInstall(r) }
                    .setNegativeButton("По-късно", null)
                    .show()
            }
        }
    }

    private fun downloadAndInstall(r: Updater.Release) {
        if (!Updater.canInstall(this)) {
            Toast.makeText(this, "Разреши „Инсталиране на неизвестни приложения“ и натисни пак", Toast.LENGTH_LONG).show()
            Updater.askInstallPermission(this)
            return
        }
        val progress = TextView(this).apply { setPadding(dp(24), dp(16), dp(24), dp(16)); text = "0%"; gravity = Gravity.CENTER }
        val dlg = AlertDialog.Builder(this).setTitle("Изтегляне...").setView(progress).setCancelable(false).show()
        thread {
            try {
                val f = Updater.download(this, r) { p -> ui.post { progress.text = "${(p * 100).toInt()}%" } }
                ui.post {
                    dlg.dismiss()
                    Updater.install(this, f)
                }
            } catch (e: Exception) {
                ui.post {
                    dlg.dismiss()
                    Toast.makeText(this, "Грешка: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    companion object {
        const val EXTRA_AUTOSTART = "autostart"
        const val EXTRA_UPDATE = "update"

        // BE стил: електрик синьо за BE Watch, злато само за знака BE.
        val ACCENT = Color.rgb(76, 158, 255)
        val BRAND = Color.rgb(245, 179, 35)
    }
}
