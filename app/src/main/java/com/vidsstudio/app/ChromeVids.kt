package com.vidsstudio.app

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.RemoteViews
import android.widget.Toast
import androidx.browser.customtabs.CustomTabColorSchemeParams
import androidx.browser.customtabs.CustomTabsClient
import androidx.browser.customtabs.CustomTabsIntent

/**
 * يفتح Google Vids داخل Chrome الحقيقي (Custom Tab) — حساب جوجل فيه مسجّل أصلاً فلا يُرفض الدخول.
 * أسفل الصفحة شريط أزرار: نسخ المشهد الحالي / التالي + نسخ / السابق.
 */
object ChromeVids {

    fun open(ctx: Context, url: String = MainActivity.HOME) {
        val toolbar = RemoteViews(ctx.packageName, R.layout.ct_toolbar)
        val clickIntent = PendingIntent.getBroadcast(
            ctx, 0, Intent(ctx, ToolbarReceiver::class.java),
            // MUTABLE: يضيف Chrome رقم الزر المضغوط إلى هذا الـ Intent
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
        )
        val colors = CustomTabColorSchemeParams.Builder()
            .setToolbarColor(0xFFF8FAFD.toInt())
            .setSecondaryToolbarColor(0xFFF8FAFD.toInt())
            .build()

        val ct = CustomTabsIntent.Builder()
            .setDefaultColorSchemeParams(colors)
            .setShowTitle(true)
            .setUrlBarHidingEnabled(false)
            .setSecondaryToolbarViews(toolbar, intArrayOf(R.id.ct_gen, R.id.ct_next, R.id.ct_copy, R.id.ct_prev), clickIntent)
            .build()

        // نفضّل Chrome لأنه المتصفح الذي يدعم الشريط السفلي وفيه حسابك غالباً
        val pkg = CustomTabsClient.getPackageName(
            ctx, listOf("com.android.chrome", "com.chrome.beta", "com.chrome.dev"), true
        ) ?: CustomTabsClient.getPackageName(ctx, null)
        if (pkg != null) ct.intent.setPackage(pkg)
        ct.intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        // يُبقي التطبيق حيّاً لتصل ضغطات الشريط + إشعار بالأزرار نفسها
        ChromeSessionService.start(ctx)

        try {
            ct.launchUrl(ctx, Uri.parse(url))
        } catch (e: Exception) {
            ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }

        if (QueueStore.isActive(ctx)) {
            val s = QueueStore.steps(ctx).getOrNull(QueueStore.index(ctx))
            if (s != null) {
                copy(ctx, s.prompt)
                Toast.makeText(ctx, "نُسخ ${s.label()} — الصقه في حقل الوصف", Toast.LENGTH_LONG).show()
            }
        }
    }

    fun copy(ctx: Context, text: String) {
        (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
            .setPrimaryClip(ClipData.newPlainText("prompt", text))
    }
}

/** يستقبل ضغطات أزرار الشريط السفلي داخل Chrome وأزرار الإشعار */
class ToolbarReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val id = intent.getIntExtra(CustomTabsIntent.EXTRA_REMOTEVIEWS_CLICKED_ID, -1)
        val steps = QueueStore.steps(ctx)
        if (!QueueStore.isActive(ctx) || steps.isEmpty()) {
            Toast.makeText(ctx, "لا توجد مشاهد — ارجع للتطبيق ← جهّز المشاهد (أو افتح ملف البرومبت)", Toast.LENGTH_LONG).show()
            return
        }
        var i = QueueStore.index(ctx).coerceIn(0, steps.lastIndex)
        when (id) {
            R.id.ct_next -> {
                if (i >= steps.lastIndex) {
                    Toast.makeText(ctx, "انتهت المشاهد 🎬 نزّل المقاطع ثم: التطبيق ← دمج", Toast.LENGTH_LONG).show()
                    return
                }
                i++
            }
            R.id.ct_prev -> i = (i - 1).coerceAtLeast(0)
        }
        QueueStore.setIndex(ctx, i)
        val s = steps[i]
        val label = "${s.label()} (${i + 1}/${steps.size})"
        ChromeVids.copy(ctx, s.prompt)

        val generate = id == R.id.ct_gen || id == R.id.ct_next
        val bot = VidsAutomator.instance
        when {
            generate && bot != null -> bot.generate(s, label)
            generate -> Toast.makeText(ctx,
                if (BuildConfig.AUTO) "نُسخ $label — للإنشاء التلقائي فعّل «Vids Studio» في إعدادات إمكانية الوصول"
                else "📋 نُسخ $label — الصقه في حقل الوصف واضغط إنشاء",
                Toast.LENGTH_LONG).show()
            else -> Toast.makeText(ctx, "📋 نُسخ $label", Toast.LENGTH_LONG).show()
        }
        SceneNotifier.update(ctx)
        try {
            val v = ctx.getSystemService(android.os.Vibrator::class.java)
            v?.vibrate(android.os.VibrationEffect.createOneShot(40, android.os.VibrationEffect.DEFAULT_AMPLITUDE))
        } catch (_: Exception) {}
    }
}
