package bg.home.motioncam

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.ImageFormat
import android.graphics.drawable.Icon
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.ImageReader
import android.media.MediaCodec
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import android.util.Range
import android.util.Size
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/** Работи във фонов режим: камера, засичане на движение, запис, уеб сървър. */
class CameraService : Service() {
    private lateinit var settings: Settings
    private lateinit var storage: Storage
    private val detector = MotionDetector()

    private var camThread: HandlerThread? = null
    private var camHandler: Handler? = null
    private var imgThread: HandlerThread? = null
    private var imgHandler: Handler? = null
    private var camera: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var reader: ImageReader? = null
    private var recorder: Recorder? = null
    private var http: HttpServer? = null
    private var discovery: Discovery? = null
    private val scheduler = Executors.newSingleThreadScheduledExecutor()

    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var multicastLock: WifiManager.MulticastLock? = null

    private var lastAnalysis = 0L
    private var lastJpeg = 0L
    @Volatile private var motionNow = false
    @Volatile private var lastMotionAt = 0L
    @Volatile var videoSize: Size? = null
        private set

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        settings = Settings(this)
        storage = Storage(this)
        createChannels()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            settings.running = false
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_RESTART_CAMERA) {
            camHandler?.post { closeCamera(); openCamera() }
            return START_STICKY
        }
        val n = buildNotification("Наблюдава")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA)
        } else {
            startForeground(NOTIF_ID, n)
        }
        if (camThread == null) {
            startEverything()
        } else if (camera == null) {
            // Пуснато отново от отвореното приложение: камерата вече е позволена.
            camHandler?.post { closeCamera(); openCamera() }
        }
        return START_STICKY
    }

    private fun startEverything() {
        settings.running = true
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "motioncam:cam").apply { acquire() }
        val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        @Suppress("DEPRECATION")
        wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "motioncam:wifi").apply { acquire() }
        multicastLock = wm.createMulticastLock("motioncam:discovery").apply { setReferenceCounted(false); acquire() }

        camThread = HandlerThread("camera").apply { start() }
        camHandler = Handler(camThread!!.looper)
        imgThread = HandlerThread("analysis").apply { start() }
        imgHandler = Handler(imgThread!!.looper)

        http = HttpServer(this, Settings.HTTP_PORT).also { it.start() }
        discovery = Discovery(Settings.DISCOVERY_PORT, Settings.HTTP_PORT).also { it.start() }

        camHandler!!.post { openCamera() }
        scheduler.scheduleWithFixedDelay({ safe { storage.cleanup(settings.keepDays, recorder?.currentName) } }, 1, 30, TimeUnit.MINUTES)
        scheduler.scheduleWithFixedDelay({ safe { updateNotification() } }, 2, 5, TimeUnit.SECONDS)
        scheduler.scheduleWithFixedDelay({ safe { checkUpdate() } }, 1, 60, TimeUnit.MINUTES)
    }

    private fun safe(block: () -> Unit) {
        try { block() } catch (e: Throwable) { Log.e(TAG, "Фонова задача", e) }
    }

    // ---------- Камера ----------

    @SuppressLint("MissingPermission")
    private fun openCamera() {
        try {
            val cm = getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val id = cm.cameraIdList.firstOrNull {
                cm.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
            } ?: cm.cameraIdList.first()
            val ch = cm.getCameraCharacteristics(id)
            val map = ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)!!

            val target = if (settings.fullHd) Size(1920, 1080) else Size(1280, 720)
            val vSize = pickVideoSize(map.getOutputSizes(MediaCodec::class.java) ?: emptyArray(), target)
            val aSize = pickAnalysisSize(map.getOutputSizes(ImageFormat.YUV_420_888) ?: emptyArray(), vSize)
            videoSize = vSize
            Log.i(TAG, "Камера $id, видео $vSize, анализ $aSize")

            val bitrate = if (vSize.width >= 1920) 6_000_000 else 3_000_000
            recorder = Recorder(
                vSize.width, vSize.height, bitrate, storage,
                rotation = { settings.rotation },
                onClipStarted = { f -> saveThumb(f) },
                onClipFinished = { scheduler.execute { safe { storage.cleanup(settings.keepDays, null) } } },
            )
            reader = ImageReader.newInstance(aSize.width, aSize.height, ImageFormat.YUV_420_888, 3).apply {
                setOnImageAvailableListener({ r -> onImage(r) }, imgHandler)
            }

            val fpsRanges = ch.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES) ?: emptyArray()
            val fps: Range<Int>? = fpsRanges.filter { it.upper in 15..30 }
                .sortedWith(compareByDescending<Range<Int>> { it.upper }.thenBy { it.lower })
                .firstOrNull()

            cm.openCamera(id, object : CameraDevice.StateCallback() {
                override fun onOpened(cam: CameraDevice) {
                    camera = cam
                    startSession(cam, fps)
                }

                override fun onDisconnected(cam: CameraDevice) {
                    Log.w(TAG, "Камерата е заета от друго приложение")
                    cam.close()
                    camera = null
                    retryLater()
                }

                override fun onError(cam: CameraDevice, error: Int) {
                    Log.e(TAG, "Грешка в камерата $error")
                    cam.close()
                    camera = null
                    retryLater()
                }
            }, camHandler)
        } catch (e: Exception) {
            Log.e(TAG, "Камерата не тръгна", e)
            retryLater()
        }
    }

    private fun startSession(cam: CameraDevice, fps: Range<Int>?) {
        val rec = recorder ?: return
        val rd = reader ?: return
        @Suppress("DEPRECATION")
        cam.createCaptureSession(listOf(rec.inputSurface, rd.surface), object : CameraCaptureSession.StateCallback() {
            override fun onConfigured(s: CameraCaptureSession) {
                session = s
                try {
                    val req = cam.createCaptureRequest(CameraDevice.TEMPLATE_RECORD).apply {
                        addTarget(rec.inputSurface)
                        addTarget(rd.surface)
                        set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                        set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
                        if (fps != null) set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, fps)
                    }
                    s.setRepeatingRequest(req.build(), null, camHandler)
                    detector.reset()
                } catch (e: Exception) {
                    Log.e(TAG, "setRepeatingRequest", e)
                    retryLater()
                }
            }

            override fun onConfigureFailed(s: CameraCaptureSession) {
                Log.e(TAG, "Сесията на камерата не се настрои")
                retryLater()
            }
        }, camHandler)
    }

    private fun retryLater() {
        camHandler?.postDelayed({ closeCamera(); openCamera() }, 5000)
    }

    private fun closeCamera() {
        try { session?.close() } catch (_: Exception) {}
        session = null
        try { camera?.close() } catch (_: Exception) {}
        camera = null
        recorder?.release()
        recorder = null
        try { reader?.close() } catch (_: Exception) {}
        reader = null
    }

    private fun onImage(r: ImageReader) {
        val img = try { r.acquireLatestImage() } catch (e: Exception) { null } ?: return
        try {
            val now = System.currentTimeMillis()
            if (now - lastAnalysis >= 150) {
                lastAnalysis = now
                val y = img.planes[0]
                val moving = detector.process(y.buffer, y.rowStride, y.pixelStride, img.width, img.height, settings.sensitivity)
                motionNow = moving
                if (moving) {
                    lastMotionAt = now
                    recorder?.recordUntilMs = now + settings.tailSeconds * 1000L
                }
            }
            // JPEG: често, ако някой гледа; при движение 2 пъти в секунда (за миниатюрата); иначе на 2 сек.
            val interval = when {
                LiveFrame.viewers.get() > 0 -> 90L
                motionNow -> 500L
                else -> 2000L
            }
            if (now - lastJpeg >= interval) {
                lastJpeg = now
                LiveFrame.publish(LiveFrame.toJpeg(img, 70))
            }
        } catch (e: Exception) {
            Log.e(TAG, "Анализ", e)
        } finally {
            img.close()
        }
    }

    private fun saveThumb(mp4: File) {
        val j = LiveFrame.jpeg ?: return
        storage.thumbFor(mp4).writeBytes(j)
    }

    // ---------- Състояние за уеб страницата ----------

    fun statusJson(): String {
        val b = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = b?.let { it.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) * 100 / maxOf(1, it.getIntExtra(BatteryManager.EXTRA_SCALE, 100)) } ?: -1
        val plugged = (b?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
        val temp = (b?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10.0
        val clips = storage.clips()
        val vs = videoSize
        return buildString {
            append('{')
            append("\"name\":").append(Json.str(Build.MANUFACTURER + " " + Build.MODEL)).append(',')
            append("\"version\":").append(Json.str(BuildConfig.VERSION_NAME)).append(',')
            append("\"camera\":").append(camera != null && session != null).append(',')
            append("\"motion\":").append(motionNow).append(',')
            append("\"motionLevel\":").append(detector.lastLevel).append(',')
            append("\"lastMotion\":").append(lastMotionAt).append(',')
            append("\"recording\":").append(Json.str(recorder?.currentName)).append(',')
            append("\"clips\":").append(clips.size).append(',')
            append("\"usedBytes\":").append(clips.sumOf { it.size }).append(',')
            append("\"freeBytes\":").append(storage.freeBytes()).append(',')
            append("\"battery\":").append(level).append(',')
            append("\"charging\":").append(plugged).append(',')
            append("\"temperature\":").append(temp).append(',')
            append("\"video\":").append(Json.str(vs?.let { "${it.width}x${it.height}" })).append(',')
            append("\"sensitivity\":").append(settings.sensitivity).append(',')
            append("\"rotation\":").append(settings.rotation).append(',')
            append("\"keepDays\":").append(settings.keepDays).append(',')
            append("\"tailSeconds\":").append(settings.tailSeconds).append(',')
            append("\"fullHd\":").append(settings.fullHd).append(',')
            append("\"time\":").append(System.currentTimeMillis())
            append('}')
        }
    }

    fun clipsJson(): String {
        val rec = recorder?.currentName
        val list = storage.clips()
        return buildString {
            append('[')
            list.forEachIndexed { i, c ->
                if (i > 0) append(',')
                append("{\"name\":").append(Json.str(c.name))
                append(",\"start\":").append(c.start)
                append(",\"size\":").append(c.size)
                append(",\"duration\":").append(storage.durationMs(c, rec))
                append(",\"recording\":").append(c.name == rec)
                append(",\"thumb\":").append(if (c.hasThumb) Json.str(c.name.removeSuffix(".mp4") + ".jpg") else "null")
                append('}')
            }
            append(']')
        }
    }

    fun storage() = storage

    fun applySettings(params: Map<String, String>) {
        params["sensitivity"]?.toIntOrNull()?.let { settings.sensitivity = it }
        params["rotation"]?.toIntOrNull()?.let { settings.rotation = it }
        params["keepDays"]?.toIntOrNull()?.let { settings.keepDays = it; scheduler.execute { safe { storage.cleanup(settings.keepDays, recorder?.currentName) } } }
        params["tailSeconds"]?.toIntOrNull()?.let { settings.tailSeconds = it }
        params["fullHd"]?.let { v ->
            val b = v == "1" || v == "true"
            if (b != settings.fullHd) {
                settings.fullHd = b
                camHandler?.post { closeCamera(); openCamera() }
            }
        }
    }

    // ---------- Известия ----------

    private fun createChannels() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH_RUN, "Работа на камерата", NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(NotificationChannel(CH_UPDATE, "Нови версии", NotificationManager.IMPORTANCE_DEFAULT))
    }

    private fun buildNotification(state: String): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, CameraService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        val ip = Net.localIp()
        return Notification.Builder(this, CH_RUN)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("MotionCam: $state")
            .setContentText(if (ip != null) "http://$ip:${Settings.HTTP_PORT}" else "Няма връзка с Wi-Fi")
            .setOngoing(true)
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(Icon.createWithResource(this, R.drawable.ic_stat), "Спри", stop).build())
            .build()
    }

    private var lastState = ""

    private fun updateNotification() {
        val state = when {
            camera == null -> "камерата не е включена"
            recorder?.currentName != null -> "ЗАПИСВА"
            else -> "наблюдава"
        } + "|" + Net.localIp()
        if (state == lastState) return
        lastState = state
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotification(state.substringBefore('|')))
    }

    private fun checkUpdate() {
        if (System.currentTimeMillis() - settings.lastUpdateCheck < 20 * 3600_000L) return
        settings.lastUpdateCheck = System.currentTimeMillis()
        val r = Updater.latest() ?: return
        if (!Updater.isNewer(r)) return
        val open = PendingIntent.getActivity(
            this, 2, Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_UPDATE, true),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = Notification.Builder(this, CH_UPDATE)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("Нова версия на MotionCam ${r.versionName}")
            .setContentText("Докосни, за да я инсталираш")
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        getSystemService(NotificationManager::class.java).notify(UPDATE_NOTIF_ID, n)
    }

    override fun onDestroy() {
        instance = null
        scheduler.shutdownNow()
        http?.stop()
        discovery?.stop()
        val h = camHandler
        if (h != null) {
            h.post { closeCamera() }
        }
        camThread?.quitSafely()
        imgThread?.quitSafely()
        try { camThread?.join(3000) } catch (_: InterruptedException) {}
        LiveFrame.clear()
        try { wakeLock?.release() } catch (_: Exception) {}
        try { wifiLock?.release() } catch (_: Exception) {}
        try { multicastLock?.release() } catch (_: Exception) {}
        super.onDestroy()
    }

    companion object {
        private const val TAG = "CameraService"
        const val ACTION_STOP = "bg.home.motioncam.STOP"
        const val ACTION_RESTART_CAMERA = "bg.home.motioncam.RESTART_CAMERA"
        private const val CH_RUN = "run"
        private const val CH_UPDATE = "update"
        private const val NOTIF_ID = 1
        private const val UPDATE_NOTIF_ID = 2

        @Volatile var instance: CameraService? = null
            private set

        fun start(ctx: Context) {
            ctx.startForegroundService(Intent(ctx, CameraService::class.java))
        }

        fun stop(ctx: Context) {
            Settings(ctx).running = false
            ctx.stopService(Intent(ctx, CameraService::class.java))
        }

        /** Размер за видеото: точно търсения или най-близкия 16:9. */
        fun pickVideoSize(sizes: Array<Size>, target: Size): Size {
            if (sizes.isEmpty()) return target
            sizes.firstOrNull { it.width == target.width && it.height == target.height }?.let { return it }
            val wide = sizes.filter { abs(it.width.toFloat() / it.height - 16f / 9f) < 0.02f && it.width <= target.width }
            val pool = wide.ifEmpty { sizes.filter { it.width <= target.width }.ifEmpty { sizes.toList() } }
            return pool.maxBy { it.width * it.height }
        }

        /** Малък кадър за анализа и живото видео, със същите пропорции, около 640 ширина. */
        fun pickAnalysisSize(sizes: Array<Size>, video: Size): Size {
            if (sizes.isEmpty()) return Size(640, 480)
            val ratio = video.width.toFloat() / video.height
            val same = sizes.filter { abs(it.width.toFloat() / it.height - ratio) < 0.02f && it.width in 320..1024 }
            val pool = same.ifEmpty { sizes.filter { it.width in 320..1024 }.ifEmpty { sizes.toList() } }
            return pool.minBy { abs(it.width - 640) }
        }
    }
}
