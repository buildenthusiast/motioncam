package bg.home.motioncam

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
            Log.w("BootReceiver", "Не може да се пусне услугата", e)
        }
    }
}
