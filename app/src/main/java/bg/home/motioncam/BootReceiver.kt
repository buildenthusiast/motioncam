package bg.home.motioncam

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/**
 * След рестарт на телефона или след обновяване пуска записа отново, ако е бил включен.
 * Android не дава на фонова услуга да ползва камерата, ако е пусната отзад, затова
 * първо се отваря приложението (в MIUI трябва разрешение „Автостарт“ и
 * „Показване на изскачащи прозорци при работа във фонов режим“).
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (!Settings(ctx).running) return
        try {
            ctx.startActivity(
                Intent(ctx, MainActivity::class.java)
                    .putExtra(MainActivity.EXTRA_AUTOSTART, true)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        } catch (e: Exception) {
            Log.w("BootReceiver", "Не може да се отвори приложението", e)
        }
        try {
            CameraService.start(ctx)
        } catch (e: Exception) {
            // От Android 15 камерата не може да тръгне директно след рестарт: остава известието отдолу.
            Log.w("BootReceiver", "Не може да се пусне услугата", e)
        }
        remind(ctx)
    }

    /** Известие „Докосни, за да продължи наблюдението“, ако приложението не е успяло да се отвори само. */
    private fun remind(ctx: Context) {
        try {
            val nm = ctx.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CH_BOOT, "Продължаване след рестарт", NotificationManager.IMPORTANCE_HIGH))
            val open = PendingIntent.getActivity(
                ctx, 3, Intent(ctx, MainActivity::class.java).putExtra(MainActivity.EXTRA_AUTOSTART, true),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val n = Notification.Builder(ctx, CH_BOOT)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle("BE Watch е спрян след рестарт")
                .setContentText("Докосни, за да продължи наблюдението")
                .setContentIntent(open)
                .setAutoCancel(true)
                .build()
            nm.notify(BOOT_NOTIF_ID, n)
        } catch (e: Exception) {
            Log.w("BootReceiver", "Не може да се покаже известие", e)
        }
    }

    companion object {
        private const val CH_BOOT = "boot"
        const val BOOT_NOTIF_ID = 3
    }
}
