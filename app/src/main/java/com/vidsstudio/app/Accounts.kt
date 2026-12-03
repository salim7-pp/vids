package com.vidsstudio.app

import android.content.Context
import android.net.Uri
import android.widget.Toast

/**
 * حسابات جوجل المحفوظة للتبديل السريع في Vids.
 * التبديل يفتح Vids بالحساب المطلوب (authuser=البريد)، ويبقى طابور المشاهد كما هو
 * فتكمل من نفس المشهد. يجب أن تكون الحسابات مسجّلة مسبقاً في Chrome.
 */
object Accounts {
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("app", Context.MODE_PRIVATE)

    fun list(ctx: Context): MutableList<String> =
        (prefs(ctx).getString("accounts", "") ?: "").split('\n').map { it.trim() }.filter { it.isNotEmpty() }.toMutableList()

    fun save(ctx: Context, l: List<String>) =
        prefs(ctx).edit().putString("accounts", l.joinToString("\n")).apply()

    fun current(ctx: Context) = prefs(ctx).getInt("account_idx", 0)

    /**
     * vids.google.com يُعيد التوجيه ويُسقط authuser فيبقى الحساب الافتراضي.
     * لذلك نمرّ بمختار الحسابات من جوجل مع تحديد البريد، ثم نتابع مباشرة إلى Vids
     * على docs.google.com/videos بنفس الحساب.
     */
    fun urlFor(email: String): String {
        val target = "https://docs.google.com/videos/?authuser=" + Uri.encode(email)
        return "https://accounts.google.com/AccountChooser" +
            "?Email=" + Uri.encode(email) +
            "&continue=" + Uri.encode(target)
    }

    /** شاشة اختيار الحساب من جوجل (عند عدم وجود حسابات محفوظة) */
    const val CHOOSER = "https://accounts.google.com/AccountChooser?continue=https%3A%2F%2Fdocs.google.com%2Fvideos%2F"

    fun open(ctx: Context, index: Int) {
        val l = list(ctx)
        if (l.isEmpty()) {
            ChromeVids.open(ctx, CHOOSER, copyScene = false)
            return
        }
        val i = ((index % l.size) + l.size) % l.size
        prefs(ctx).edit().putInt("account_idx", i).apply()
        Toast.makeText(ctx, "👤 ${l[i]}  (${i + 1}/${l.size}) — المشهد كما هو", Toast.LENGTH_LONG).show()
        ChromeVids.open(ctx, urlFor(l[i]), copyScene = true)
    }

    /** الانتقال للحساب التالي (عند انتهاء الحد اليومي للحساب الحالي) */
    fun next(ctx: Context): String {
        val l = list(ctx)
        if (l.isEmpty()) {
            open(ctx, 0)
            return "اختر حساباً — أضف حساباتك من التطبيق ← المزيد ← الحسابات"
        }
        open(ctx, current(ctx) + 1)
        return "👤 ${l[((current(ctx)) % l.size)]}"
    }
}
