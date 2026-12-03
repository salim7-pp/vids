package com.vidsstudio.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ClipData
import android.content.ClipboardManager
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
import android.widget.Toast
import kotlin.math.abs

/**
 * لوحة صغيرة عائمة تظهر فوق Chrome أثناء العمل في Google Vids:
 * تعرض المشهد الحالي، زر «نسخ» لنسخ البرومبت ثم لصقه في Vids، و«التالي»/«السابق».
 * تُسحب بالإصبع وتُطوى بلمسة على العنوان.
 */
class FloatingPanelService : Service() {

    companion object {
        private const val CHANNEL = "panel"
        const val ACTION_STOP = "stop"

        fun start(ctx: Context) {
            val i = Intent(ctx, FloatingPanelService::class.java)
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
        }
    }

    private lateinit var wm: WindowManager
    private var root: LinearLayout? = null
    private lateinit var params: WindowManager.LayoutParams
    private lateinit var title: TextView
    private lateinit var body: LinearLayout
    private lateinit var promptView: TextView
    private var steps: List<Step> = emptyList()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { stopSelf(); return START_NOT_STICKY }
        startAsForeground()
        if (root == null) createPanel()
        steps = QueueStore.steps(this)
        render()
        return START_NOT_STICKY
    }

    private fun startAsForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "لوحة المشاهد", NotificationManager.IMPORTANCE_LOW))
        }
        val stop = PendingIntent.getService(
            this, 1, Intent(this, FloatingPanelService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        val n: Notification = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_agenda)
            .setContentTitle("لوحة المشاهد تعمل فوق Chrome")
            .setContentText("المس لإغلاقها")
            .setContentIntent(stop)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 34) startForeground(7, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(7, n)
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun createPanel() {
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        params = WindowManager.LayoutParams(
            dp(300), WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.START; x = dp(12); y = dp(140) }

        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = GradientDrawable().apply {
                setColor(0xF2FFFFFF.toInt()); cornerRadius = dp(16).toFloat()
                setStroke(dp(1), 0xFF1A73E8.toInt())
            }
            elevation = dp(8).toFloat()
        }

        title = TextView(this).apply {
            setTextColor(0xFF0B57D0.toInt()); textSize = 14f; setTypeface(typeface, Typeface.BOLD)
        }
        panel.addView(title)

        body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        promptView = TextView(this).apply {
            setTextColor(0xFF1F1F1F.toInt()); textSize = 12f; maxLines = 4
            textDirection = View.TEXT_DIRECTION_ANY_RTL; setPadding(0, dp(4), 0, dp(6))
        }
        body.addView(promptView)

        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun btn(label: String, color: Int, action: () -> Unit) = Button(this).apply {
            text = label; textSize = 13f; isAllCaps = false; setTextColor(0xFFFFFFFF.toInt())
            background = GradientDrawable().apply { setColor(color); cornerRadius = dp(18).toFloat() }
            setOnClickListener { action() }
        }
        val lp = { LinearLayout.LayoutParams(0, dp(38), 1f).apply { marginEnd = dp(4) } }
        row.addView(btn("السابق", 0xFF5F6368.toInt()) { move(-1) }, lp())
        row.addView(btn("نسخ", 0xFF1A73E8.toInt()) { copyCurrent() }, LinearLayout.LayoutParams(0, dp(38), 1.3f).apply { marginEnd = dp(4) })
        row.addView(btn("التالي", 0xFF188038.toInt()) { move(1) }, lp())
        row.addView(btn("✕", 0xFFB3261E.toInt()) { stopSelf() }, LinearLayout.LayoutParams(dp(40), dp(38)))
        body.addView(row)
        panel.addView(body)

        // سحب اللوحة من العنوان، ولمسة واحدة تطويها
        title.setOnTouchListener(object : View.OnTouchListener {
            var sx = 0; var sy = 0; var tx = 0f; var ty = 0f; var moved = false
            override fun onTouch(v: View, e: MotionEvent): Boolean {
                when (e.action) {
                    MotionEvent.ACTION_DOWN -> { sx = params.x; sy = params.y; tx = e.rawX; ty = e.rawY; moved = false }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = e.rawX - tx; val dy = e.rawY - ty
                        if (abs(dx) > 8 || abs(dy) > 8) moved = true
                        params.x = sx + dx.toInt(); params.y = sy + dy.toInt()
                        wm.updateViewLayout(root, params)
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

    private fun current(): Step? = steps.getOrNull(QueueStore.index(this))

    private fun render() {
        val s = current()
        if (s == null) {
            title.text = "⠿ لا يوجد طابور مشاهد"
            promptView.text = "افتح التطبيق ← «مشاهد» والصق البرومبت أولاً."
            return
        }
        title.text = "⠿ ${s.label()}  •  ${QueueStore.index(this) + 1}/${steps.size}"
        promptView.text = s.prompt
    }

    private fun copyCurrent() {
        val s = current() ?: return
        (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager)
            .setPrimaryClip(ClipData.newPlainText("prompt", s.prompt))
        Toast.makeText(this, "نُسخ ${s.label()} — الصقه في Vids ثم احفظ المقطع", Toast.LENGTH_SHORT).show()
    }

    private fun move(d: Int) {
        val i = (QueueStore.index(this) + d).coerceIn(0, (steps.size - 1).coerceAtLeast(0))
        QueueStore.setIndex(this, i)
        render()
        if (d > 0 && i == steps.lastIndex) Toast.makeText(this, "هذا آخر مقطع 🎬", Toast.LENGTH_SHORT).show()
    }

    override fun onDestroy() {
        root?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        root = null
        super.onDestroy()
    }
}
