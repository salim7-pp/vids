package com.vidsstudio.app

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.util.Base64
import android.view.View
import android.webkit.*
import android.widget.*
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.button.MaterialButton
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

class MainActivity : AppCompatActivity() {

    companion object {
        const val HOME = "https://vids.google.com/"
    }

    private lateinit var web: WebView
    private lateinit var progress: ProgressBar
    private lateinit var swipe: SwipeRefreshLayout
    private val main = Handler(Looper.getMainLooper())
    private val prefs by lazy { getSharedPreferences("app", Context.MODE_PRIVATE) }

    // ---- طابور المشاهد ----
    private var steps: List<Step> = emptyList()
    private var stepIndex = 0
    private var autoGenerate = false

    private var fileCallback: ValueCallback<Array<Uri>>? = null

    private val pickFiles = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        val data = res.data
        val uris: Array<Uri>? = when {
            res.resultCode != RESULT_OK || data == null -> null
            data.clipData != null -> Array(data.clipData!!.itemCount) { data.clipData!!.getItemAt(it).uri }
            data.data != null -> arrayOf(data.data!!)
            else -> null
        }
        fileCallback?.onReceiveValue(uris)
        fileCallback = null
    }

    /** الحقل الذي سيُملأ بنص الملف (نافذة المشاهد المفتوحة) */
    private var fileTarget: EditText? = null

    private val openPromptFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        thread {
            try {
                val text = FileText.read(this, uri)
                main.post {
                    val target = fileTarget
                    if (target != null) {
                        target.setText(text)
                        toast("فُتح: ${FileText.displayName(this, uri)}")
                    } else {
                        prefs.edit().putString("q_text", text).apply()
                        showScenesDialog()
                    }
                }
            } catch (e: Exception) {
                main.post { toast(e.message ?: "تعذّرت قراءة الملف") }
            }
        }
    }

    /** يقرأ البرومبت المنسوخ من الحافظة */
    private fun clipboardText(): String {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip = cm.primaryClip ?: return ""
        return (0 until clip.itemCount).joinToString("\n") { clip.getItemAt(it).coerceToText(this).toString() }.trim()
    }

    /** من صفحة البداية: يأخذ البرومبت المنسوخ ويقسّمه مباشرة */
    private fun pasteFromClipboard() {
        val t = clipboardText()
        if (t.isBlank()) { toast("الحافظة فارغة — انسخ البرومبت كاملاً أولاً"); return }
        prefs.edit().putString("q_text", t).apply()
        fileTarget = null
        showScenesDialog()
    }

    private fun pickPromptFile() = openPromptFile.launch(arrayOf(
        "text/*", "application/vnd.openxmlformats-officedocument.wordprocessingml.document", "application/octet-stream"
    ))

    private val pickVideoForFrame = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) extractLastFrame(uri)
    }

    // ============================================================

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        web = findViewById(R.id.web)
        progress = findViewById(R.id.progress)
        swipe = findViewById(R.id.swipe)

        setupWebView()
        setupBottomBar()
        setupRunner()
        restoreQueue()

        swipe.setOnRefreshListener { web.reload() }
        swipe.setOnChildScrollUpCallback { _, _ -> web.scrollY > 0 }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (web.canGoBack()) web.goBack() else finish()
            }
        })

        if (savedInstanceState != null) web.restoreState(savedInstanceState)
        else {
            loadStart()
            // إذن الإشعارات: لإشعار المشهد الحالي وأزراره
            if (android.os.Build.VERSION.SDK_INT >= 33 &&
                checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
            ) notifPermission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
            // وضع Chrome: نفتح Vids مباشرة عند تشغيل التطبيق
            if (chromeMode()) main.postDelayed({ openChromeWithPanel() }, 400)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        web.saveState(outState)
    }

    override fun onResume() {
        super.onResume()
        if (chromeMode() && (web.url ?: "").startsWith("https://vidsstudio.local")) loadStart()
        if (QueueStore.isActive(this) && steps.isNotEmpty()) {
            stepIndex = QueueStore.index(this).coerceIn(0, steps.lastIndex)
            renderRunner()
        }
    }

    override fun onPause() {
        super.onPause()
        CookieManager.getInstance().flush()
    }

    // ================= WebView =================

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)

        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            mediaPlaybackRequiresUserGesture = false
            allowFileAccess = false
            loadWithOverviewMode = true
            useWideViewPort = true
            builtInZoomControls = true
            displayZoomControls = false
            setSupportMultipleWindows(false)
            javaScriptCanOpenWindowsAutomatically = true
        }
        applyUserAgent()

        web.addJavascriptInterface(Bridge(), "VidsStudio")

        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val url = request.url
                val scheme = url.scheme ?: return false
                if (scheme == "http" || scheme == "https") return false
                // روابط intent:// و mailto: وغيرها تُفتح خارج التطبيق
                return try {
                    val i = if (scheme == "intent") Intent.parseUri(url.toString(), Intent.URI_INTENT_SCHEME)
                    else Intent(Intent.ACTION_VIEW, url)
                    startActivity(i); true
                } catch (e: Exception) { true }
            }

            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                if (Stealth.isSignInRejected(url)) onSignInRejected()
            }

            override fun onPageFinished(view: WebView, url: String) {
                swipe.isRefreshing = false
                if (Stealth.isSignInRejected(url)) { onSignInRejected(); return }
                // احتياط: كشف الصفحة من نصها إن تغيّر رابطها
                if (url.contains("accounts.google.com")) {
                    view.evaluateJavascript(
                        "(function(){var t=document.body?document.body.innerText:'';" +
                        "return /(may not be secure|ne sont peut-être pas sécurisés|قد لا يكون آمن|Couldn.t sign you in|Impossible de vous connecter)/i.test(t);})()"
                    ) { r -> if (r == "true") onSignInRejected() }
                }
            }
        }

        web.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView, newProgress: Int) {
                progress.progress = newProgress
                progress.visibility = if (newProgress < 100) View.VISIBLE else View.GONE
            }

            override fun onShowFileChooser(
                view: WebView, callback: ValueCallback<Array<Uri>>, params: FileChooserParams
            ): Boolean {
                fileCallback?.onReceiveValue(null)
                fileCallback = callback
                val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    val types = params.acceptTypes.filter { it.isNotBlank() }
                    type = if (types.size == 1) types[0] else "*/*"
                    if (types.size > 1) putExtra(Intent.EXTRA_MIME_TYPES, types.toTypedArray())
                    putExtra(Intent.EXTRA_ALLOW_MULTIPLE, params.mode == FileChooserParams.MODE_OPEN_MULTIPLE)
                }
                return try {
                    pickFiles.launch(Intent.createChooser(intent, "اختر ملفاً")); true
                } catch (e: Exception) {
                    fileCallback = null; false
                }
            }

            override fun onPermissionRequest(request: PermissionRequest) {
                // ميكروفون/كاميرا للتسجيل داخل Vids
                main.post { request.grant(request.resources) }
            }
        }

        web.setDownloadListener { url, userAgent, contentDisposition, mimeType, _ ->
            val guessed = URLUtil.guessFileName(url, contentDisposition, mimeType)
            val name = nameForDownload(guessed, mimeType)
            if (url.startsWith("blob:")) {
                web.evaluateJavascript(blobJs(url, mimeType, name), null)
            } else if (url.startsWith("data:")) {
                saveDataUrl(url, name)
            } else {
                downloadHttp(url, userAgent, mimeType, name)
            }
        }
    }

    /** الوضع الافتراضي جوال: واجهة Chrome جوال متطابقة بالكامل تمر من فحص جوجل أكثر من وضع سطح المكتب */
    private fun applyUserAgent() {
        Stealth.apply(web, prefs.getBoolean("desktop2", false))
    }

    private var rejectShown = false

    /**
     * عند رفض جوجل لتسجيل الدخول داخل التطبيق: ننتقل تلقائياً إلى وضع Chrome
     * (Vids يُفتح في Chrome الحقيقي حيث الحساب مسجّل، مع شريط أزرار المشاهد أسفله).
     */
    private fun onSignInRejected() {
        if (rejectShown) return
        rejectShown = true
        prefs.edit().putBoolean("chrome_mode", true).apply()
        loadStart()
        openChromeWithPanel()
        main.postDelayed({ rejectShown = false }, 3000)
    }

    /** شرح تفعيل خدمة الإنشاء التلقائي (إمكانية الوصول) */
    private fun showAutomatorSetup() {
        if (!BuildConfig.AUTO) {
            AlertDialog.Builder(this)
                .setTitle("الإنشاء التلقائي غير موجود في هذه النسخة")
                .setMessage("هذه النسخة العادية (lite) بدون إذن إمكانية الوصول حتى لا يحظرها Play Protect.\n\n" +
                    "الأزرار تنسخ المشهد الصحيح بالترتيب: الصقه في Vids واضغط إنشاء.\n" +
                    "للإنشاء التلقائي ثبّت نسخة VidsStudio-auto.apk.")
                .setPositiveButton("حسناً", null).show()
            return
        }
        val on = VidsAutomator.isEnabled(this)
        AlertDialog.Builder(this)
            .setTitle(if (on) "الإنشاء التلقائي مفعّل ✓" else "تفعيل الإنشاء التلقائي")
            .setMessage(
                "حتى يكتب التطبيق المشهد في Vids ويضغط «إنشاء» بنفسه داخل Chrome:\n\n" +
                "1) في الصفحة التالية اختر «التطبيقات المثبّتة» أو «الخدمات المنزّلة».\n" +
                "2) اختر «Vids Studio — الإنشاء التلقائي» وفعّله.\n\n" +
                "إن ظهر «إعداد مقيّد» (أندرويد 13+): ارجع ← اضغط مطولاً على أيقونة التطبيق ← معلومات التطبيق ← ⋮ أعلى الشاشة ← «السماح بالإعدادات المقيّدة»، ثم أعد المحاولة."
            )
            .setPositiveButton("فتح الإعدادات") { _, _ ->
                startActivity(Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
            .setNeutralButton("معلومات التطبيق") { _, _ ->
                startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            }
            .setNegativeButton("إغلاق", null).show()
    }

    /** إدارة حسابات جوجل للتبديل السريع في Vids */
    private fun showAccounts() {
        val list = Accounts.list(this)
        val cur = Accounts.current(this)
        val items = list.mapIndexed { i, e -> (if (i == cur) "● " else "○ ") + e }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("حسابات Vids")
            .apply {
                if (items.isEmpty()) setMessage(
                    "أضف بريد كل حساب جوجل تستعمله في Vids.\n\n" +
                    "عند انتهاء الحد اليومي لحساب، اضغط 👤 في اللوحة العائمة فيُفتح Vids بالحساب التالي وتكمل من نفس المشهد.\n\n" +
                    "مهم: كل حساب يجب أن يكون مُضافاً مسبقاً في Chrome (صورة الحساب ← إضافة حساب)."
                )
                else setItems(items) { _, which ->
                    AlertDialog.Builder(this@MainActivity).setTitle(list[which])
                        .setPositiveButton("فتح Vids بهذا الحساب") { _, _ ->
                            if (android.provider.Settings.canDrawOverlays(this@MainActivity)) FloatingPanelService.start(this@MainActivity)
                            Accounts.open(this@MainActivity, which)
                        }
                        .setNeutralButton("حذف") { _, _ ->
                            list.removeAt(which); Accounts.save(this@MainActivity, list); showAccounts()
                        }
                        .setNegativeButton("رجوع") { _, _ -> showAccounts() }.show()
                }
            }
            .setPositiveButton("➕ إضافة حساب") { _, _ ->
                val input = EditText(this).apply {
                    hint = "name@gmail.com"
                    inputType = android.text.InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
                    textDirection = View.TEXT_DIRECTION_LTR
                }
                val box = FrameLayout(this).apply { setPadding(48, 16, 48, 0); addView(input) }
                AlertDialog.Builder(this).setTitle("بريد حساب جوجل").setView(box)
                    .setPositiveButton("حفظ") { _, _ ->
                        val e = input.text.toString().trim()
                        if (e.contains("@")) { list.add(e); Accounts.save(this, list) } else toast("بريد غير صالح")
                        showAccounts()
                    }
                    .setNegativeButton("إلغاء") { _, _ -> showAccounts() }.show()
            }
            .setNeutralButton("اختيار من جوجل") { _, _ ->
                ChromeVids.open(this, Accounts.CHOOSER, copyScene = false)
            }
            .setNegativeButton("إغلاق", null)
            .show()
    }

    private fun chromeMode() = prefs.getBoolean("chrome_mode", true)

    /** الصفحة الرئيسية: Vids داخل التطبيق، أو صفحة بداية محلية في وضع Chrome */
    private fun loadStart() {
        if (!chromeMode()) { web.loadUrl(HOME); return }
        val active = QueueStore.isActive(this)
        val html = """
            <!doctype html><html dir="rtl"><head><meta name="viewport" content="width=device-width,initial-scale=1">
            <style>
              body{font-family:sans-serif;background:#F8FAFD;color:#1F1F1F;margin:0;padding:24px 20px}
              h1{font-size:24px;margin:8px 0 4px;color:#0B57D0} p{color:#444746;line-height:1.7;font-size:15px}
              .b{display:block;width:100%;box-sizing:border-box;border:0;border-radius:28px;padding:16px;
                 font-size:17px;margin:12px 0;color:#fff;background:#1A73E8;font-weight:bold}
              .g{background:#188038} .o{background:#fff;color:#0B57D0;border:1px solid #C4C7C5}
              ol{padding-inline-start:20px;line-height:1.9;color:#444746;font-size:14px}
              .card{background:#fff;border-radius:16px;padding:14px 16px;margin-top:18px;border:1px solid #E3E3E3}
            </style></head><body>
            <h1>🎬 Vids Studio</h1>
            <p>يُفتح Google Vids في Chrome حيث حسابك مسجّل، وفي أسفله أزرار المشاهد.</p>
            <button class="b" style="background:#7B1FA2" onclick="VidsStudio.paste()">📋 الصق البرومبت المنسوخ</button>
            <button class="b o" onclick="VidsStudio.openFile()">📄 أو افتح ملف البرومبت</button>
            <button class="b" onclick="VidsStudio.openVids()">افتح Google Vids</button>
            <button class="b g" onclick="VidsStudio.scenes()">${if (active) "تعديل المشاهد" else "جهّز المشاهد (الصق البرومبت)"}</button>
            <button class="b o" onclick="VidsStudio.merge()">دمج المقاطع المنزّلة</button>
            <button class="b o" onclick="VidsStudio.accounts()">👤 الحسابات</button>
            ${if (!BuildConfig.AUTO) ""
              else if (VidsAutomator.isEnabled(this)) "<p>✅ الإنشاء التلقائي مفعّل</p>"
              else "<button class=\"b o\" onclick=\"VidsStudio.enableAuto()\">⚙️ فعّل الإنشاء التلقائي</button>"}
            <div class="card"><b>الطريقة</b><ol>
              <li>انسخ البرومبت كاملاً ← «الصق البرومبت المنسوخ» — يقسّمه إلى مشاهد (≤30ث) ← ابدأ.</li>
              <li>«افتح Google Vids» وافتح مشروعاً ← لوحة «إنشاء فيديو من الذكاء الاصطناعي».</li>
              <li>اضغط «▶ إنشاء» أسفل الشاشة — ${if (BuildConfig.AUTO) "يكتب المشهد ويضغط الإنشاء" else "ينسخ المشهد: الصقه واضغط إنشاء في Vids"}.</li>
              <li>بعد انتهائه اضغط «إنشاء التالي» — يكمل بنفس الشخصيات.</li>
              <li>في النهاية: «دمج» ← إضافة ← ترتيب حسب وقت التنزيل ← دمج وتحميل.</li>
            </ol></div>
            </body></html>
        """.trimIndent()
        web.loadDataWithBaseURL("https://vidsstudio.local/", html, "text/html", "utf-8", null)
    }

    private val overlayPermission = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (android.provider.Settings.canDrawOverlays(this)) openChromeWithPanel(copySceneOnOpen)
        else { toast("بدون الإذن تظهر الأزرار في الإشعار فقط"); ChromeVids.open(this, copyScene = copySceneOnOpen) }
    }

    private val notifPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    /** يفتح Vids في Chrome مع لوحة أزرار المشاهد العائمة فوقه */
    /** false عند لصق البرومبت كاملاً في Vids: لا نستبدل الحافظة بالمشهد الأول */
    private var copySceneOnOpen = true

    private fun openChromeWithPanel(copyScene: Boolean = true) {
        copySceneOnOpen = copyScene
        if (!android.provider.Settings.canDrawOverlays(this)) {
            AlertDialog.Builder(this)
                .setTitle("إذن واحد مطلوب")
                .setMessage("أزرار «إنشاء» و«إنشاء التالي» تظهر كلوحة صغيرة فوق Chrome.\n\nفي الصفحة التالية فعّل «الظهور فوق التطبيقات» لـ Vids Studio ثم ارجع.")
                .setPositiveButton("فتح الإعدادات") { _, _ ->
                    overlayPermission.launch(Intent(
                        android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:$packageName")
                    ))
                }
                .setNegativeButton("بدون لوحة") { _, _ -> ChromeVids.open(this, copyScene = copySceneOnOpen) }
                .show()
            return
        }
        ChromeVids.open(this, copyScene = copySceneOnOpen)
    }

    /** إذا كان طابور المشاهد يعمل، يُسمّى الملف حسب ترتيب المشهد */
    private fun nameForDownload(guessed: String, mime: String?): String {
        val step = currentStep() ?: return guessed
        val isVideo = (mime ?: "").startsWith("video/") || guessed.endsWith(".mp4", true)
        return if (isVideo) step.fileName() else guessed
    }

    private fun downloadHttp(url: String, ua: String, mime: String?, name: String) {
        toast("جارٍ التنزيل: $name")
        val cookies = CookieManager.getInstance().getCookie(url)
        thread {
            try {
                val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                    setRequestProperty("User-Agent", ua)
                    if (cookies != null) setRequestProperty("Cookie", cookies)
                    instanceFollowRedirects = true
                }
                val type = mime?.takeIf { it.isNotBlank() && it != "application/octet-stream" }
                    ?: conn.contentType ?: guessMime(name)
                conn.inputStream.use { MediaSaver.saveDownload(this, name, type, it) }
                main.post { onDownloadSaved(name) }
            } catch (e: Exception) {
                main.post { toast("فشل التنزيل: ${e.message}") }
            }
        }
    }

    private fun saveDataUrl(dataUrl: String, name: String) {
        thread {
            try {
                val comma = dataUrl.indexOf(',')
                val meta = dataUrl.substring(5, comma)
                val mime = meta.substringBefore(';').ifBlank { guessMime(name) }
                val bytes = Base64.decode(dataUrl.substring(comma + 1), Base64.DEFAULT)
                MediaSaver.saveDownload(this, name, mime, ByteArrayInputStream(bytes))
                main.post { onDownloadSaved(name) }
            } catch (e: Exception) {
                main.post { toast("فشل الحفظ: ${e.message}") }
            }
        }
    }

    private fun blobJs(url: String, mime: String?, name: String): String {
        val u = JSONObject.quote(url)
        val m = JSONObject.quote(mime ?: "")
        val n = JSONObject.quote(name)
        return """
            (function(){
              fetch($u).then(function(r){return r.blob();}).then(function(b){
                var fr=new FileReader();
                fr.onloadend=function(){ VidsStudio.saveDataUrl(fr.result, $n, $m || b.type); };
                fr.readAsDataURL(b);
              }).catch(function(e){ VidsStudio.toast('تعذّر التنزيل: '+e); });
            })();
        """.trimIndent()
    }

    private fun onDownloadSaved(name: String) {
        val step = currentStep()
        if (step != null && name == step.fileName()) {
            toast("حُفظ ${step.label()} ✓")
            if (stepIndex < steps.lastIndex) {
                stepIndex++
                saveQueueIndex()
                renderRunner()
                toast("التالي: ${currentStep()?.label()}")
            } else {
                toast("اكتملت كل المشاهد 🎬 افتح «دمج» لتجميعها بالترتيب")
                renderRunner()
            }
        } else {
            toast("حُفظ في المعرض: $name")
        }
    }

    inner class Bridge {
        @JavascriptInterface
        fun saveDataUrl(dataUrl: String, name: String, mime: String) {
            this@MainActivity.saveDataUrl(
                if (mime.isNotBlank() && dataUrl.startsWith("data:;")) dataUrl.replaceFirst("data:;", "data:$mime;") else dataUrl,
                name
            )
        }

        @JavascriptInterface
        fun toast(msg: String) { main.post { this@MainActivity.toast(msg) } }

        @JavascriptInterface
        fun accounts() { main.post { showAccounts() } }

        @JavascriptInterface
        fun paste() { main.post { pasteFromClipboard() } }

        @JavascriptInterface
        fun openFile() { main.post { fileTarget = null; pickPromptFile() } }

        @JavascriptInterface
        fun enableAuto() { main.post { showAutomatorSetup() } }

        @JavascriptInterface
        fun openVids() { main.post { openChromeWithPanel() } }

        @JavascriptInterface
        fun scenes() { main.post { showScenesDialog() } }

        @JavascriptInterface
        fun merge() { main.post { startActivity(Intent(this@MainActivity, MergeActivity::class.java)) } }

        @JavascriptInterface
        fun clickDownload() { main.post { clickVidsDownload() } }
    }

    // ================= إدخال النص في حقل Vids =================

    /** يكتب النص في الحقل النشط داخل الصفحة (حتى داخل الإطارات) */
    private fun insertIntoPage(text: String, then: ((Boolean) -> Unit)? = null) {
        copy(text)
        val js = """
            (function(t){
              function deep(d){ var e=d.activeElement;
                while(e && e.tagName==='IFRAME'){ try{ d=e.contentDocument; e=d.activeElement; }catch(x){ break; } }
                if(e && e.shadowRoot && e.shadowRoot.activeElement) e=e.shadowRoot.activeElement;
                return e; }
              var e=deep(document);
              if(!e || e===document.body){
                var c=document.querySelectorAll('textarea,[contenteditable="true"],input[type="text"]');
                for(var i=c.length-1;i>=0;i--){ var r=c[i].getBoundingClientRect(); if(r.width>0&&r.height>0){ e=c[i]; break; } }
              }
              if(!e) return 'none';
              e.focus();
              if(e.tagName==='TEXTAREA'||e.tagName==='INPUT'){
                var proto=e.tagName==='TEXTAREA'?HTMLTextAreaElement.prototype:HTMLInputElement.prototype;
                Object.getOwnPropertyDescriptor(proto,'value').set.call(e,t);
                e.dispatchEvent(new Event('input',{bubbles:true}));
                e.dispatchEvent(new Event('change',{bubbles:true}));
                return 'ok';
              }
              if(e.isContentEditable){
                var d=e.ownerDocument; d.execCommand('selectAll',false,null);
                d.execCommand('insertText',false,t);
                return 'ok';
              }
              return 'none';
            })(${JSONObject.quote(text)});
        """.trimIndent()
        web.evaluateJavascript(js) { res ->
            val ok = res?.contains("ok") == true
            if (!ok) toast("نُسخ النص — اضغط مطولاً على حقل الوصف في Vids واختر «لصق»")
            then?.invoke(ok)
        }
    }

    /** محاولة الضغط على زر الإنشاء القريب (تجريبي، يعتمد على واجهة Vids) */
    private fun clickGenerate() {
        val js = """
            (function(){
              var re=/^(generate|create|إنشاء|انشاء|توليد|أنشئ)/i;
              var docs=[document];
              document.querySelectorAll('iframe').forEach(function(f){ try{ if(f.contentDocument) docs.push(f.contentDocument);}catch(x){} });
              for(var k=0;k<docs.length;k++){
                var b=docs[k].querySelectorAll('button,[role="button"]');
                for(var i=b.length-1;i>=0;i--){
                  var el=b[i], t=((el.getAttribute('aria-label')||'')+' '+(el.innerText||'')).trim();
                  var r=el.getBoundingClientRect();
                  if(re.test(t) && r.width>0 && !el.disabled && el.getAttribute('aria-disabled')!=='true'){ el.click(); return 'clicked'; }
                }
              }
              return 'notfound';
            })();
        """.trimIndent()
        web.evaluateJavascript(js) { res ->
            if (res?.contains("clicked") != true) toast("لم أجد زر الإنشاء — اضغطه يدوياً")
        }
    }

    // ================= الشريط السفلي =================

    private fun setupBottomBar() {
        val bar = findViewById<BottomNavigationView>(R.id.bottomBar)
        bar.menu.setGroupCheckable(0, false, true)
        bar.setOnItemSelectedListener { item ->
            when (item.itemId) {
                R.id.nav_scenes -> showScenesDialog()
                R.id.nav_extend -> showExtendDialog()
                R.id.nav_frame -> pickVideoForFrame.launch("video/*")
                R.id.nav_merge -> startActivity(Intent(this, MergeActivity::class.java))
                R.id.nav_more -> showMoreMenu()
            }
            false
        }
    }

    private fun showMoreMenu() {
        val desktop = prefs.getBoolean("desktop2", false)
        val items = arrayOf(
            "قوالب الأوامر",
            "فتح Google Vids في Chrome",
            if (chromeMode()) "تجربة Vids داخل التطبيق (قد يرفض جوجل الدخول)" else "العودة إلى وضع Chrome (مستحسن)",
            if (desktop) "التبديل إلى وضع الجوال" else "التبديل إلى وضع سطح المكتب",
            "إظهار لوحة الأزرار العائمة",
            "تفعيل الإنشاء التلقائي",
            "👤 الحسابات (التبديل عند انتهاء الحد اليومي)",
            "مسح بيانات الجلسة"
        )
        AlertDialog.Builder(this).setItems(items) { _, which ->
            when (which) {
                0 -> startActivity(Intent(this, PromptsActivity::class.java))
                1 -> openChromeWithPanel()
                2 -> {
                    prefs.edit().putBoolean("chrome_mode", !chromeMode()).apply()
                    loadStart()
                }
                3 -> {
                    prefs.edit().putBoolean("desktop2", !desktop).apply()
                    applyUserAgent(); web.reload()
                }
                4 -> openChromeWithPanel()
                5 -> showAutomatorSetup()
                6 -> showAccounts()
                7 -> AlertDialog.Builder(this)
                    .setMessage("سيتم تسجيل خروجك من حساب جوجل داخل التطبيق. متابعة؟")
                    .setPositiveButton("مسح") { _, _ ->
                        CookieManager.getInstance().removeAllCookies(null)
                        WebStorage.getInstance().deleteAllData()
                        web.clearCache(true); loadStart()
                    }.setNegativeButton("إلغاء", null).show()
            }
        }.show()
    }

    // ================= المشاهد بالترتيب =================

    private fun showScenesDialog() {
        val v = layoutInflater.inflate(R.layout.dialog_scenes, null)
        val text = v.findViewById<EditText>(R.id.scenesText)
        val sec = v.findViewById<EditText>(R.id.sceneSeconds)
        val clip = v.findViewById<EditText>(R.id.clipSeconds)
        val style = v.findViewById<EditText>(R.id.styleText)
        val auto = v.findViewById<CheckBox>(R.id.autoGenerate)
        val preview = v.findViewById<TextView>(R.id.scenesPreview)
        fileTarget = text
        v.findViewById<MaterialButton>(R.id.btnOpenFile).setOnClickListener { pickPromptFile() }
        v.findViewById<MaterialButton>(R.id.btnPaste).setOnClickListener {
            val t = clipboardText()
            if (t.isBlank()) toast("الحافظة فارغة") else text.setText(t)
        }

        text.setText(prefs.getString("q_text", ""))
        sec.setText(prefs.getInt("q_sec", 30).toString())
        clip.setText(prefs.getInt("q_clip2", 30).toString())
        style.setText(prefs.getString("q_style", ""))
        auto.isChecked = prefs.getBoolean("q_auto", false)

        fun build(): List<Step> {
            val s = (sec.text.toString().toIntOrNull() ?: 30).coerceIn(1, ScenePlanner.MAX_SCENE_SECONDS)
            val c = (clip.text.toString().toIntOrNull() ?: 30).coerceIn(2, ScenePlanner.MAX_SCENE_SECONDS)
            val scenes = ScenePlanner.parse(text.text.toString(), s)
            return ScenePlanner.plan(scenes, c, style.text.toString(), extendTemplate(),
                ScenePlanner.characterBible(text.text.toString()))
        }

        val refresh = {
            val st = build()
            val scenesCount = st.map { it.scene.number }.distinct().size
            val total = st.sumOf { it.seconds }
            val bible = ScenePlanner.characterBible(text.text.toString())
            preview.text = if (st.isEmpty()) "" else
                "$scenesCount مشهد ← ${st.size} مقطع بالترتيب • المدة الكلية ≈ ${total / 60}:%02d".format(total % 60) +
                (if (bible.isNotBlank()) "\n👥 الشخصيات تُضاف لكل مشهد: " + bible.take(90) + (if (bible.length > 90) "…" else "")
                 else "\n💡 اكتب وصف الشخصيات قبل «مشهد 1» لتبقى نفسها في كل المقاطع")
        }
        val watcher = object : TextWatcher {
            override fun afterTextChanged(s: Editable?) = refresh()
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        }
        listOf(text, sec, clip, style).forEach { it.addTextChangedListener(watcher) }
        refresh()

        val d = AlertDialog.Builder(this)
            .setTitle("إنشاء المشاهد بالترتيب")
            .setView(v)
            .setPositiveButton("ابدأ", null)
            .setNeutralButton("نسخ لـ Vids", null)
            .setNegativeButton("إلغاء", null)
            .create()
        d.setOnShowListener {
            d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val st = build()
                if (st.isEmpty()) { toast("الصق المشاهد أولاً"); return@setOnClickListener }
                prefs.edit()
                    .putString("q_text", text.text.toString())
                    .putInt("q_sec", sec.text.toString().toIntOrNull() ?: 30)
                    .putInt("q_clip2", clip.text.toString().toIntOrNull() ?: 30)
                    .putString("q_style", style.text.toString())
                    .putBoolean("q_auto", auto.isChecked)
                    .putBoolean("q_active", true)
                    .putInt("q_index", 0)
                    .apply()
                steps = st; stepIndex = 0; autoGenerate = auto.isChecked
                renderRunner()
                d.dismiss()
                SceneNotifier.update(this)
                if (chromeMode()) {
                    loadStart()
                    AlertDialog.Builder(this)
                        .setTitle("${st.map { it.scene.number }.distinct().size} مشهد جاهز ✓")
                        .setMessage("سيُفتح Vids في Chrome والمشهد الأول منسوخ. الصقه في حقل الوصف، وبعد تنزيل كل مقطع اضغط «التالي + نسخ» أسفل الشاشة.")
                        .setPositiveButton("افتح Vids") { _, _ -> openChromeWithPanel() }
                        .setNegativeButton("لاحقاً", null).show()
                } else toast("افتح مشروعاً في Vids وانقر على حقل وصف الفيديو، ثم «نسخ وافتح Vids»")
            }
            d.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                val sSec = (sec.text.toString().toIntOrNull() ?: 30).coerceIn(1, ScenePlanner.MAX_SCENE_SECONDS)
                val full = ScenePlanner.forVids(text.text.toString(), sSec, style.text.toString())
                if (text.text.isBlank()) { toast("الصق البرومبت أولاً"); return@setOnClickListener }
                AlertDialog.Builder(this).setTitle("البرومبت الجاهز لـ Vids")
                    .setMessage(full)
                    .setPositiveButton("📋 نسخ وفتح Vids") { _, _ ->
                        prefs.edit().putString("q_text", text.text.toString()).apply()
                        d.dismiss()
                        main.postDelayed({
                            copy(full)
                            toast("نُسخ — الصقه في «إنشاء الفيديو» داخل Vids")
                            openChromeWithPanel(copyScene = false)
                        }, 150)
                    }
                    .setNeutralButton("نسخ فقط") { _, _ -> copy(full); toast("نُسخ البرومبت الجاهز") }
                    .setNegativeButton("إغلاق", null).show()
            }
        }
        d.show()
    }

    private fun extendTemplate(): String =
        PromptStore.all(this).firstOrNull()?.body
            ?: "Continue seamlessly from the previous shot: {مشهد}. Next: {حركة}."

    private fun restoreQueue() {
        if (!prefs.getBoolean("q_active", false)) return
        val s = prefs.getInt("q_sec", 30).coerceIn(1, ScenePlanner.MAX_SCENE_SECONDS)
        val c = prefs.getInt("q_clip2", 30).coerceIn(2, ScenePlanner.MAX_SCENE_SECONDS)
        steps = QueueStore.steps(this)
        stepIndex = prefs.getInt("q_index", 0).coerceIn(0, (steps.size - 1).coerceAtLeast(0))
        autoGenerate = prefs.getBoolean("q_auto", false)
        renderRunner()
    }

    private fun saveQueueIndex() = prefs.edit().putInt("q_index", stepIndex).apply()

    private fun currentStep(): Step? =
        if (prefs.getBoolean("q_active", false)) steps.getOrNull(stepIndex) else null

    private fun setupRunner() {
        findViewById<MaterialButton>(R.id.btnInsert).setOnClickListener {
            val step = currentStep() ?: return@setOnClickListener
            if (chromeMode()) { QueueStore.setIndex(this, stepIndex); openChromeWithPanel(); return@setOnClickListener }
            insertIntoPage(step.prompt) { ok ->
                if (ok && autoGenerate) main.postDelayed({ clickGenerate() }, 700)
                else if (ok) toast("أُدخل ${step.label()} — اضغط إنشاء ثم نزّل المقطع")
            }
        }
        findViewById<MaterialButton>(R.id.btnNext).setOnClickListener {
            if (stepIndex < steps.lastIndex) { stepIndex++; saveQueueIndex(); renderRunner() }
            else toast("هذا آخر مقطع")
        }
        findViewById<MaterialButton>(R.id.btnPrev).setOnClickListener {
            if (stepIndex > 0) { stepIndex--; saveQueueIndex(); renderRunner() }
        }
        findViewById<MaterialButton>(R.id.btnStop).setOnClickListener {
            AlertDialog.Builder(this).setMessage("إيقاف طابور المشاهد؟")
                .setPositiveButton("إيقاف") { _, _ ->
                    prefs.edit().putBoolean("q_active", false).apply()
                    renderRunner()
                }.setNegativeButton("متابعة", null).show()
        }
        findViewById<MaterialButton>(R.id.btnDownloadScene).setOnClickListener { downloadCurrentScene() }
        findViewById<MaterialButton>(R.id.btnDownloadMerged).setOnClickListener { downloadMerged() }
        findViewById<TextView>(R.id.runnerPrompt).setOnClickListener {
            val step = currentStep() ?: return@setOnClickListener
            AlertDialog.Builder(this).setTitle(step.label()).setMessage(step.prompt)
                .setPositiveButton("نسخ") { _, _ -> copy(step.prompt); toast("نُسخ") }
                .setNegativeButton("إغلاق", null).show()
        }
    }

    private fun renderRunner() {
        val panel = findViewById<View>(R.id.runner)
        val step = currentStep()
        if (step == null) { panel.visibility = View.GONE; return }
        panel.visibility = View.VISIBLE
        val scenes = steps.map { it.scene.number }.distinct().size
        findViewById<TextView>(R.id.runnerLabel).text = step.label()
        findViewById<TextView>(R.id.runnerCount).text = "${stepIndex + 1}/${steps.size} مقطع • $scenes مشهد"
        findViewById<TextView>(R.id.runnerPrompt).text = step.prompt
        findViewById<ProgressBar>(R.id.runnerProgress).apply {
            max = steps.size; progress = stepIndex
        }
    }

    // ================= تحميل المشهد / المشاهد مدمجة =================

    /**
     * يحفظ المقطع المعروض حالياً في Vids باسم المشهد الحالي.
     * 1) يبحث عن عنصر <video> في الصفحة ويحمّل مصدره.
     * 2) إن تعذّر، يضغط زر «تنزيل» في واجهة Vids (والتنزيل يُسمّى تلقائياً بترتيب المشهد).
     */
    private fun downloadCurrentScene() {
        val step = currentStep() ?: run { toast("لا يوجد طابور مشاهد"); return }
        if (chromeMode()) {
            AlertDialog.Builder(this).setTitle("تحميل ${step.label()}")
                .setMessage("في Vids داخل Chrome: افتح المقطع ← ⋮ ← تنزيل.\nيُحفظ في مجلد التنزيلات، ثم ادمج المقاطع من «دمج» مع «ترتيب حسب وقت التنزيل».")
                .setPositiveButton("افتح Vids") { _, _ -> openChromeWithPanel() }
                .setNegativeButton("حسناً", null).show()
            return
        }
        val js = """
            (function(){
              var docs=[document];
              document.querySelectorAll('iframe').forEach(function(f){ try{ if(f.contentDocument) docs.push(f.contentDocument);}catch(x){} });
              var best=null, bestScore=-1;
              docs.forEach(function(d){ d.querySelectorAll('video').forEach(function(v){
                var src=v.currentSrc||v.src||''; if(!src){ var s=v.querySelector('source'); if(s) src=s.src; }
                if(!src) return;
                var r=v.getBoundingClientRect();
                var score=(r.width*r.height)+(v.paused?0:1e7)+(v.duration>0?1e3:0);
                if(score>bestScore){ bestScore=score; best={src:src, mime:(v.querySelector('source')||{}).type||'video/mp4'}; }
              });});
              return JSON.stringify(best);
            })();
        """.trimIndent()
        web.evaluateJavascript(js) { res ->
            val obj = try {
                val inner = JSONObject("{\"v\":$res}").opt("v")
                if (inner is String && inner != "null") JSONObject(inner) else null
            } catch (e: Exception) { null }
            val src = obj?.optString("src").orEmpty()
            val name = step.fileName()
            when {
                src.startsWith("http") -> downloadHttp(src, web.settings.userAgentString, "video/mp4", name)
                src.startsWith("data:") -> saveDataUrl(src, name)
                src.startsWith("blob:") -> web.evaluateJavascript(blobJsOrClick(src, name), null)
                else -> clickVidsDownload()
            }
        }
    }

    /** blob مأخوذ من بث (MediaSource) لا يمكن قراءته، فنلجأ إلى زر التنزيل في Vids */
    private fun blobJsOrClick(url: String, name: String): String {
        val u = JSONObject.quote(url); val n = JSONObject.quote(name)
        return """
            (function(){
              fetch($u).then(function(r){ if(!r.ok) throw 1; return r.blob(); }).then(function(b){
                if(!b || b.size<1000 || !(b.type||'video').match(/video|octet/)) throw 1;
                var fr=new FileReader();
                fr.onloadend=function(){ VidsStudio.saveDataUrl(fr.result, $n, b.type||'video/mp4'); };
                fr.readAsDataURL(b);
              }).catch(function(){ VidsStudio.clickDownload(); });
            })();
        """.trimIndent()
    }

    private fun clickVidsDownload() {
        val js = """
            (function(){
              var re=/(download|تنزيل|تحميل)/i;
              var b=document.querySelectorAll('button,[role="button"],[role="menuitem"],a');
              for(var i=0;i<b.length;i++){
                var el=b[i], t=((el.getAttribute('aria-label')||'')+' '+(el.getAttribute('data-tooltip')||'')+' '+(el.innerText||''));
                var r=el.getBoundingClientRect();
                if(re.test(t) && r.width>0){ el.click(); return 'clicked'; }
              }
              return 'notfound';
            })();
        """.trimIndent()
        web.evaluateJavascript(js) { res ->
            if (res?.contains("clicked") == true) toast("ضُغط زر التنزيل في Vids — سيُحفظ باسم ${currentStep()?.fileName()}")
            else toast("لم أجد المقطع. افتحه في Vids ثم اختر «تنزيل» من قائمته — سيُسمّى بترتيب المشهد تلقائياً")
        }
    }

    private var mergeDialog: AlertDialog? = null

    /** يجمع كل مقاطع المشاهد المحفوظة بالترتيب في فيديو واحد ويحفظه في المعرض */
    private fun downloadMerged() {
        if (Merger.isRunning) { toast("الدمج جارٍ بالفعل"); return }
        val clips = Merger.findSceneClips(this)
        if (clips.isEmpty()) { toast("لم تُحفظ أي مقاطع بعد — استخدم «تحميل المشهد» أولاً"); return }

        val expected = steps.size
        val missing = steps.filter { s -> clips.none { it.name.startsWith(s.fileName().removeSuffix(".mp4")) } }
        val list = clips.joinToString("\n") { "• " + it.name }
        val warn = if (missing.isNotEmpty() && expected > 0)
            "\n\n⚠️ ينقص ${missing.size} من $expected: " + missing.take(6).joinToString("، ") { it.label() } else ""

        AlertDialog.Builder(this)
            .setTitle("دمج ${clips.size} مقطع بالترتيب")
            .setMessage(list + warn)
            .setPositiveButton("دمج وتحميل") { _, _ -> runMerge(clips) }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun runMerge(clips: List<Clip>) {
        val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100; setPadding(48, 32, 48, 0)
        }
        mergeDialog = AlertDialog.Builder(this)
            .setTitle("جارٍ الدمج…")
            .setView(bar)
            .setCancelable(false)
            .setNegativeButton("إلغاء") { _, _ -> Merger.cancel() }
            .show()
        val outName = "scenes_merged_${System.currentTimeMillis() / 1000}.mp4"
        // كل مقطع مقيّد بـ 30 ثانية كحد أقصى
        Merger.merge(this, clips, outName, maxSecondsPerClip = ScenePlanner.MAX_SCENE_SECONDS, listener = object : Merger.Listener {
            override fun onProgress(percent: Int) { bar.progress = percent; mergeDialog?.setTitle("جارٍ الدمج… $percent%") }
            override fun onDone(savedName: String, uri: Uri?) {
                mergeDialog?.dismiss()
                AlertDialog.Builder(this@MainActivity)
                    .setTitle("الفيديو المدمج جاهز 🎬")
                    .setMessage("حُفظ في المعرض: Movies/VidsStudio/$savedName")
                    .setPositiveButton("مشاركة") { _, _ ->
                        if (uri != null) startActivity(Intent.createChooser(
                            Intent(Intent.ACTION_SEND).setType("video/mp4").putExtra(Intent.EXTRA_STREAM, uri)
                                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "مشاركة الفيديو"))
                    }
                    .setNeutralButton("تشغيل") { _, _ ->
                        if (uri != null) startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "video/mp4")
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                    }
                    .setNegativeButton("إغلاق", null).show()
            }
            override fun onError(message: String) {
                mergeDialog?.dismiss()
                toast("فشل الدمج: $message")
            }
        })
    }

    // ================= التمديد =================

    private fun showExtendDialog() {
        val v = layoutInflater.inflate(R.layout.dialog_extend, null)
        val spinner = v.findViewById<Spinner>(R.id.templateSpinner)
        val scene = v.findViewById<EditText>(R.id.sceneInput)
        val action = v.findViewById<EditText>(R.id.actionInput)
        val preview = v.findViewById<TextView>(R.id.extendPreview)
        val templates = PromptStore.all(this)

        spinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, templates.map { it.title })
        scene.setText(prefs.getString("last_scene", ""))

        fun current() = PromptStore.fill(
            templates.getOrNull(spinner.selectedItemPosition)?.body ?: "",
            scene.text.toString(), action.text.toString()
        )
        val update = { preview.text = current() }
        spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, view: View?, pos: Int, id: Long) = update()
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
        val w = object : TextWatcher {
            override fun afterTextChanged(s: Editable?) = update()
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        }
        scene.addTextChangedListener(w); action.addTextChangedListener(w)
        update()

        AlertDialog.Builder(this)
            .setTitle("تمديد المقطع")
            .setView(v)
            .setPositiveButton("أدخل في Vids") { _, _ ->
                prefs.edit().putString("last_scene", scene.text.toString()).apply()
                insertIntoPage(current())
            }
            .setNeutralButton("نسخ") { _, _ -> copy(current()); toast("نُسخ الأمر") }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    // ================= آخر لقطة =================

    /** يستخرج آخر إطار من فيديو ويحفظه صورة لاستخدامها كبداية للمقطع التالي في Vids */
    private fun extractLastFrame(uri: Uri) {
        toast("جارٍ استخراج آخر لقطة…")
        thread {
            val r = MediaMetadataRetriever()
            try {
                r.setDataSource(this, uri)
                val durMs = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                val target = ((durMs - 40).coerceAtLeast(0)) * 1000
                val bmp = r.getFrameAtTime(target, MediaMetadataRetriever.OPTION_CLOSEST)
                    ?: r.getFrameAtTime(target, MediaMetadataRetriever.OPTION_PREVIOUS_SYNC)
                    ?: throw IllegalStateException("لا يوجد إطار")
                val out = ByteArrayOutputStream()
                bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
                val name = "last_frame_${System.currentTimeMillis()}.png"
                MediaSaver.saveImage(this, name, "image/png", ByteArrayInputStream(out.toByteArray()))
                main.post {
                    AlertDialog.Builder(this)
                        .setTitle("حُفظت آخر لقطة ✓")
                        .setMessage("الصورة في المعرض داخل مجلد VidsStudio.\nفي Vids اختر إنشاء فيديو من صورة وارفعها كبداية، ثم استخدم «تمديد» لكتابة ما يحدث بعدها — هكذا يتصل المقطعان بسلاسة.")
                        .setPositiveButton("حسناً", null).show()
                }
            } catch (e: Exception) {
                main.post { toast("تعذّر الاستخراج: ${e.message}") }
            } finally {
                try { r.release() } catch (_: Exception) {}
            }
        }
    }

    // ================= أدوات =================

    private fun copy(text: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("prompt", text))
    }

    private fun guessMime(name: String): String =
        MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())
            ?: "application/octet-stream"

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
}
