package com.vidsstudio.app

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs

/**
 * لوحة أزرار المشاهد العائمة فوق Chrome.
 * الضغط يُعالج داخل التطبيق مباشرة (لا يمر عبر Chrome)، لذلك تعمل على كل الهواتف.
 * اسحبها من العنوان، ولمسة على العنوان تطويها.
 */
class FloatingPanelService : Service() {

    companion object {
        const val ACTION_STOP = "stop"

        fun start(ctx: Context) {
            try { ctx.startForegroundService(Intent(ctx, FloatingPanelService::class.java)) } catch (_: Exception) {}
        }

        fun stop(ctx: Context) {
            ctx.startService(Intent(ctx, FloatingPanelService::class.java).setAction(ACTION_STOP))
        }
    }

    private lateinit var wm: WindowManager
    private var root: LinearLayout? = null
    private lateinit var params: WindowManager.LayoutParams
    private lateinit var title: TextView
    private lateinit var status: TextView
    private lateinit var body: LinearLayout

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopForeground(STOP_FOREGROUND_REMOVE); stopSelf(); return START_NOT_STICKY
        }
        val n = SceneNotifier.build(this)
        if (Build.VERSION.SDK_INT >= 34) startForeground(SceneNotifier.ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(SceneNotifier.ID, n)
        if (root == null) createPanel()
        render(null)
        return START_STICKY
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun createPanel() {
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        val w = (resources.displayMetrics.widthPixels - dp(24)).coerceAtMost(dp(420))
        params = WindowManager.LayoutParams(
            w, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            // لا تأخذ لوحة المفاتيح ولا تمنع الكتابة في Vids
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL; y = dp(90) }

        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setPadding(dp(10), dp(8), dp(10), dp(10))
            background = GradientDrawable().apply {
                setColor(0xF7FFFFFF.toInt()); cornerRadius = dp(18).toFloat()
                setStroke(dp(1), 0xFF1A73E8.toInt())
            }
            elevation = dp(10).toFloat()
        }

        title = TextView(this).apply {
            setTextColor(0xFF0B57D0.toInt()); textSize = 14f; setTypeface(typeface, Typeface.BOLD)
            setPadding(dp(4), dp(2), dp(4), dp(4))
        }
        panel.addView(title)

        body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        status = TextView(this).apply {
            setTextColor(0xFF444746.toInt()); textSize = 12f; maxLines = 2
            setPadding(dp(4), 0, dp(4), dp(6))
        }
        body.addView(status)

        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun btn(text: String, color: Int, weight: Float, action: Int) = Button(this).apply {
            this.text = text; textSize = 13f; isAllCaps = false; setTextColor(0xFFFFFFFF.toInt())
            minHeight = 0; minimumHeight = 0; setPadding(dp(4), 0, dp(4), 0)
            background = GradientDrawable().apply { setColor(color); cornerRadius = dp(20).toFloat() }
            setOnClickListener { render(SceneActions.perform(this@FloatingPanelService, action)) }
            row.addView(this, LinearLayout.LayoutParams(0, dp(44), weight).apply { marginEnd = dp(5) })
        }
        btn("إنشاء التالي ◀", 0xFF188038.toInt(), 1.35f, SceneActions.NEXT)
        btn("▶ إنشاء", 0xFF1A73E8.toInt(), 1f, SceneActions.GENERATE)
        btn("📋", 0xFF5F6368.toInt(), 0.5f, SceneActions.COPY)
        btn("↩", 0xFF5F6368.toInt(), 0.5f, SceneActions.PREV)
        // تبديل الحساب عند انتهاء الحد اليومي
        row.addView(Button(this).apply {
            text = "👤"; textSize = 14f; setTextColor(0xFFFFFFFF.toInt()); minHeight = 0; minimumHeight = 0
            setPadding(dp(2), 0, dp(2), 0)
            background = GradientDrawable().apply { setColor(0xFF7B1FA2.toInt()); cornerRadius = dp(20).toFloat() }
            setOnClickListener { render(Accounts.next(this@FloatingPanelService)) }
        }, LinearLayout.LayoutParams(0, dp(44), 0.5f).apply { marginEnd = dp(5) })
        row.addView(Button(this).apply {
            text = "✕"; textSize = 13f; setTextColor(0xFFFFFFFF.toInt()); minHeight = 0; minimumHeight = 0
            background = GradientDrawable().apply { setColor(0xFFB3261E.toInt()); cornerRadius = dp(20).toFloat() }
            setOnClickListener { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf() }
        }, LinearLayout.LayoutParams(dp(40), dp(44)))
        body.addView(row)
        panel.addView(body)

        // سحب من العنوان، ولمسة تطوي/تفتح
        title.setOnTouchListener(object : View.OnTouchListener {
            var sx = 0; var sy = 0; var tx = 0f; var ty = 0f; var moved = false
            override fun onTouch(v: View, e: MotionEvent): Boolean {
                when (e.action) {
                    MotionEvent.ACTION_DOWN -> { sx = params.x; sy = params.y; tx = e.rawX; ty = e.rawY; moved = false }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = e.rawX - tx; val dy = e.rawY - ty
                        if (abs(dx) > 10 || abs(dy) > 10) moved = true
                        params.x = sx + dx.toInt()
                        params.y = sy - dy.toInt() // الجاذبية من الأسفل
                        root?.let { wm.updateViewLayout(it, params) }
                    }
                    MotionEvent.ACTION_UP -> if (!moved) {
                        body.visibility = if (body.visibility == View.VISIBLE) View.GONE else View.VISIBLE
                    }
                }
                return true
            }
        })

        root = panel
        wm.addView(panel, params)
    }

    private fun render(msg: String?) {
        val steps = if (QueueStore.isActive(this)) QueueStore.steps(this) else emptyList()
        val i = QueueStore.index(this).coerceIn(0, (steps.size - 1).coerceAtLeast(0))
        val s = steps.getOrNull(i)
        title.text = if (s == null) "⠿ Vids Studio — لا توجد مشاهد"
        else "⠿ ${s.label()}  •  ${i + 1}/${steps.size}"
        status.text = msg ?: (s?.prompt?.take(110) ?: "افتح التطبيق ← افتح ملف البرومبت")
    }

    override fun onDestroy() {
        root?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        root = null
        super.onDestroy()
    }
}
