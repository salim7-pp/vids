package com.vidsstudio.app

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Toast

/**
 * خدمة إمكانية الوصول: تكتب برومبت المشهد في حقل الوصف داخل Google Vids (في Chrome)
 * ثم تضغط زر الإرسال/الإنشاء بنفسها. للأجزاء التالية من نفس المشهد تختار أولاً تبويب «إطالة المدة».
 * لا تقرأ ولا ترسل أي بيانات؛ تعمل فقط عند ضغطك زراً من أزرار التطبيق.
 */
class VidsAutomator : AccessibilityService() {

    companion object {
        @Volatile var instance: VidsAutomator? = null
            private set

        fun isEnabled(ctx: Context): Boolean {
            val list = Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
            val me = ComponentName(ctx, VidsAutomator::class.java).flattenToString()
            return list.split(':').any { it.equals(me, true) || it.endsWith("/.VidsAutomator", true) && it.startsWith(ctx.packageName) }
        }

        private val SEND = Regex("^(إرسال|ارسال|send|submit|generate|إنشاء الفيديو|create video|أنشئ|توليد)", RegexOption.IGNORE_CASE)
        private val EXTEND = Regex("(إطالة المدة|اطالة المدة|extend)", RegexOption.IGNORE_CASE)
        private val CREATE_TAB = Regex("^(إنشاء|انشاء|create)$", RegexOption.IGNORE_CASE)
    }

    private val main = Handler(Looper.getMainLooper())

    override fun onServiceConnected() { instance = this }
    override fun onUnbind(intent: android.content.Intent?): Boolean { instance = null; return super.onUnbind(intent) }
    override fun onDestroy() { instance = null; super.onDestroy() }
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    private fun toast(m: String) = main.post { Toast.makeText(this, m, Toast.LENGTH_LONG).show() }

    /** ينشئ مقطع هذه الخطوة في Vids */
    fun generate(step: Step, label: String) {
        val root = rootInActiveWindow
        if (root == null) { toast("افتح Vids في Chrome أولاً"); return }

        // 1) اختيار التبويب المناسب: «إطالة المدة» لجزء تالٍ من نفس المشهد، وإلا «إنشاء»
        val tab = findAll(root) { n ->
            val t = nodeLabel(n)
            if (step.isExtension) EXTEND.containsMatchIn(t) else CREATE_TAB.matches(t.trim())
        }.firstOrNull()
        if (tab != null) click(tab)

        main.postDelayed({ fillAndSend(step, label) }, if (tab != null) 900 else 50)
    }

    private fun fillAndSend(step: Step, label: String) {
        val root = rootInActiveWindow ?: run { toast("تعذّر قراءة الصفحة"); return }
        val field = findPromptField(root)
        if (field == null) {
            ChromeVids.copy(this, step.prompt)
            toast("لم أجد حقل الوصف — نُسخ $label، الصقه يدوياً")
            return
        }
        field.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, step.prompt)
        }
        var ok = field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        if (!ok) {
            // بديل: لصق من الحافظة
            ChromeVids.copy(this, step.prompt)
            ok = field.performAction(AccessibilityNodeInfo.ACTION_PASTE)
        }
        if (!ok) { toast("تعذّرت الكتابة — نُسخ $label، الصقه يدوياً"); return }

        // 2) الضغط على زر الإرسال بعد أن يتفعّل
        main.postDelayed({ pressSend(label, 0) }, 700)
    }

    private fun pressSend(label: String, attempt: Int) {
        val root = rootInActiveWindow ?: return
        val field = findPromptField(root)
        val fb = Rect().also { field?.getBoundsInScreen(it) }

        val candidates = findAll(root) { n ->
            n.isVisibleToUser && SEND.containsMatchIn(nodeLabel(n).trim()) && !CREATE_TAB.matches(nodeLabel(n).trim())
        }.filter { it.isEnabled }
        // الأقرب إلى حقل الوصف
        val btn = candidates.minByOrNull { n ->
            val r = Rect(); n.getBoundsInScreen(r)
            if (field == null) 0 else Math.abs(r.centerY() - fb.bottom) + Math.abs(r.centerX() - fb.centerX()) / 4
        }
        when {
            btn != null && click(btn) -> toast("▶ بدأ إنشاء $label")
            attempt < 3 -> main.postDelayed({ pressSend(label, attempt + 1) }, 600)
            Build.VERSION.SDK_INT >= 30 && field != null &&
                field.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id) ->
                toast("▶ أُرسل $label")
            else -> toast("كُتب $label — اضغط زر الإرسال ↑ في Vids")
        }
    }

    // ----------------- أدوات البحث في الشجرة -----------------

    private fun nodeLabel(n: AccessibilityNodeInfo): String =
        ((n.contentDescription ?: "").toString() + " " + (n.text ?: "").toString() +
            " " + (n.tooltipText ?: "")).trim()

    private fun findAll(root: AccessibilityNodeInfo, pred: (AccessibilityNodeInfo) -> Boolean): List<AccessibilityNodeInfo> {
        val out = mutableListOf<AccessibilityNodeInfo>()
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var guard = 0
        while (queue.isNotEmpty() && guard++ < 6000) {
            val n = queue.removeFirst()
            if (pred(n)) out.add(n)
            for (i in 0 until n.childCount) n.getChild(i)?.let { queue.add(it) }
        }
        return out
    }

    /** حقل الوصف: الحقل المحرَّر المُركَّز، وإلا أكبر حقل نص ظاهر */
    private fun findPromptField(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val edits = findAll(root) { it.isEditable && it.isVisibleToUser }
        edits.firstOrNull { it.isFocused }?.let { return it }
        return edits.maxByOrNull { n -> val r = Rect(); n.getBoundsInScreen(r); r.width() * r.height() }
    }

    /** يضغط العنصر أو أقرب أب قابل للضغط */
    private fun click(node: AccessibilityNodeInfo): Boolean {
        var n: AccessibilityNodeInfo? = node
        var depth = 0
        while (n != null && depth++ < 6) {
            if (n.isClickable && n.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
            n = n.parent
        }
        return false
    }
}
