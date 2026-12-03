package com.vidsstudio.app

import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.browser.customtabs.CustomTabColorSchemeParams
import androidx.browser.customtabs.CustomTabsClient
import androidx.browser.customtabs.CustomTabsIntent

/**
 * يفتح Google Vids داخل Chrome الحقيقي (Custom Tab) — حساب جوجل فيه مسجّل أصلاً فلا يُرفض الدخول.
 * أسفل الصفحة شريط أزرار: نسخ المشهد الحالي / التالي + نسخ / السابق.
 */
object ChromeVids {

    fun open(ctx: Context, url: String = MainActivity.HOME, copyScene: Boolean = true) {
        val colors = CustomTabColorSchemeParams.Builder()
            .setToolbarColor(0xFFF8FAFD.toInt())
            .setSecondaryToolbarColor(0xFFF8FAFD.toInt())
            .build()

        val ct = CustomTabsIntent.Builder()
            .setDefaultColorSchemeParams(colors)
            .setShowTitle(true)
            .setUrlBarHidingEnabled(false)
            .build()

        // نفضّل Chrome لأنه المتصفح الذي يدعم الشريط السفلي وفيه حسابك غالباً
        val pkg = CustomTabsClient.getPackageName(
            ctx, listOf("com.android.chrome", "com.chrome.beta", "com.chrome.dev"), true
        ) ?: CustomTabsClient.getPackageName(ctx, null)
        if (pkg != null) ct.intent.setPackage(pkg)
        ct.intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        // لوحة الأزرار العائمة فوق Chrome (تعمل داخل التطبيق مباشرة)،
        // وإن لم يُمنح إذن الظهور فوق التطبيقات: إشعار بالأزرار
        if (android.provider.Settings.canDrawOverlays(ctx)) FloatingPanelService.start(ctx)
        else ChromeSessionService.start(ctx)

        try {
            ct.launchUrl(ctx, Uri.parse(url))
        } catch (e: Exception) {
            ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }

        if (copyScene && QueueStore.isActive(ctx)) {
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

/** يستقبل ضغطات أزرار الإشعار */
class ToolbarReceiver : BroadcastReceiver() {
    companion object { const val EXTRA_ACTION = "scene_action" }

    override fun onReceive(ctx: Context, intent: Intent) {
        SceneActions.perform(ctx, intent.getIntExtra(EXTRA_ACTION, SceneActions.COPY))
    }
}
