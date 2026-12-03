package com.vidsstudio.app

import android.content.Context
import android.widget.Toast

/** منطق أزرار المشاهد في مكان واحد (اللوحة العائمة والإشعار) */
object SceneActions {
    const val GENERATE = 1   // إنشاء المشهد الحالي
    const val NEXT = 2       // الانتقال للتالي وإنشاؤه
    const val COPY = 3       // نسخ فقط
    const val PREV = 4       // الرجوع مشهداً

    /** يعيد رسالة الحالة لعرضها */
    fun perform(ctx: Context, action: Int): String {
        val steps = QueueStore.steps(ctx)
        if (!QueueStore.isActive(ctx) || steps.isEmpty()) {
            return say(ctx, "لا توجد مشاهد — افتح التطبيق ← افتح ملف البرومبت")
        }
        var i = QueueStore.index(ctx).coerceIn(0, steps.lastIndex)
        when (action) {
            NEXT -> {
                if (i >= steps.lastIndex) return say(ctx, "انتهت المشاهد 🎬 نزّل المقاطع ثم: التطبيق ← دمج")
                i++
            }
            PREV -> i = (i - 1).coerceAtLeast(0)
        }
        QueueStore.setIndex(ctx, i)
        val s = steps[i]
        val label = "${s.label()} (${i + 1}/${steps.size})"
        ChromeVids.copy(ctx, s.prompt)
        vibrate(ctx)
        SceneNotifier.update(ctx)

        val generate = action == GENERATE || action == NEXT
        val bot = VidsAutomator.instance
        return when {
            generate && bot != null -> { bot.generate(s, label); "⏳ جارٍ إنشاء $label" }
            generate -> say(ctx,
                if (BuildConfig.AUTO) "📋 نُسخ $label — فعّل الإنشاء التلقائي من إعدادات إمكانية الوصول"
                else "📋 نُسخ $label — الصقه في حقل الوصف واضغط إنشاء")
            else -> say(ctx, "📋 نُسخ $label")
        }
    }

    private fun say(ctx: Context, msg: String): String {
        Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
        return msg
    }

    private fun vibrate(ctx: Context) {
        try {
            ctx.getSystemService(android.os.Vibrator::class.java)
                ?.vibrate(android.os.VibrationEffect.createOneShot(40, android.os.VibrationEffect.DEFAULT_AMPLITUDE))
        } catch (_: Exception) {}
    }
}
