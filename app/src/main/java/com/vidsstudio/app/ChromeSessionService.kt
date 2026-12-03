package com.vidsstudio.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.browser.customtabs.CustomTabsIntent

/**
 * يُبقي التطبيق حيّاً أثناء العمل في Vids داخل Chrome، حتى تصل ضغطات الشريط السفلي
 * (بعض الأنظمة مثل ColorOS و MIUI توقف التطبيقات في الخلفية فتضيع الضغطات).
 * ويعرض إشعاراً فيه المشهد الحالي وأزرار «نسخ» و«التالي» كبديل.
 */
class ChromeSessionService : Service() {

    companion object {
        const val ACTION_STOP = "stop"

        fun start(ctx: Context) {
            try { ctx.startForegroundService(Intent(ctx, ChromeSessionService::class.java)) } catch (_: Exception) {}
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        val n = SceneNotifier.build(this)
        if (Build.VERSION.SDK_INT >= 34) startForeground(SceneNotifier.ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(SceneNotifier.ID, n)
        return START_STICKY
    }
}

object SceneNotifier {
    const val ID = 11
    private const val CHANNEL = "scenes"

    private fun action(ctx: Context, buttonId: Int, req: Int): PendingIntent =
        PendingIntent.getBroadcast(
            ctx, req,
            Intent(ctx, ToolbarReceiver::class.java)
                .putExtra(CustomTabsIntent.EXTRA_REMOTEVIEWS_CLICKED_ID, buttonId),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

    fun build(ctx: Context): Notification {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "المشاهد", NotificationManager.IMPORTANCE_LOW))
        }
        val steps = if (QueueStore.isActive(ctx)) QueueStore.steps(ctx) else emptyList()
        val i = QueueStore.index(ctx).coerceIn(0, (steps.size - 1).coerceAtLeast(0))
        val s = steps.getOrNull(i)

        val open = PendingIntent.getActivity(
            ctx, 20, Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        val stop = PendingIntent.getService(
            ctx, 21, Intent(ctx, ChromeSessionService::class.java).setAction(ChromeSessionService.ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE
        )

        val b = Notification.Builder(ctx, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_agenda)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
        if (s == null) {
            b.setContentTitle("Vids Studio يعمل")
                .setContentText("لا توجد مشاهد — افتح التطبيق ← جهّز المشاهد")
        } else {
            b.setContentTitle("${s.label()}  (${i + 1}/${steps.size})")
                .setContentText(s.prompt)
                .setStyle(Notification.BigTextStyle().bigText(s.prompt))
                .addAction(Notification.Action.Builder(null, "▶ إنشاء", action(ctx, R.id.ct_gen, 31)).build())
                .addAction(Notification.Action.Builder(null, "إنشاء التالي", action(ctx, R.id.ct_next, 32)).build())
        }
        b.addAction(Notification.Action.Builder(null, "إنهاء", stop).build())
        return b.build()
    }

    fun update(ctx: Context) {
        try {
            ctx.getSystemService(NotificationManager::class.java).notify(ID, build(ctx))
        } catch (_: Exception) {}
    }
}
