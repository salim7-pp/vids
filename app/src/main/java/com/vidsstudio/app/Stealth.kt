package com.vidsstudio.app

import android.os.Build
import android.webkit.WebSettings
import android.webkit.WebView
import androidx.webkit.UserAgentMetadata
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature

/**
 * يجعل WebView يبدو مثل Chrome الحقيقي أمام صفحة تسجيل دخول جوجل.
 * جوجل يكتشف WebView من ثلاث علامات:
 *  1) "; wv" و "Version/4.0" في User-Agent
 *  2) ترويسة X-Requested-With التي تحمل اسم حزمة التطبيق
 *  3) Client Hints (Sec-CH-UA و navigator.userAgentData) التي تعلن "Android WebView"
 * نزيل الثلاثة جميعاً. النتيجة غير مضمونة 100% لأن جوجل قد يغيّر طريقة الكشف،
 * لذلك يوجد بديل «Chrome + اللوحة العائمة».
 */
object Stealth {

    private const val DESKTOP_UA_TEMPLATE =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/%s Safari/537.36"

    fun apply(web: WebView, desktop: Boolean) {
        val s = web.settings
        val defaultUa = WebSettings.getDefaultUserAgent(web.context)
        val chromeFull = Regex("Chrome/([0-9.]+)").find(defaultUa)?.groupValues?.get(1) ?: "131.0.0.0"
        val chromeMajor = chromeFull.substringBefore('.')

        // 1) User-Agent مطابق لـ Chrome (نفس الإصدار الفعلي لمحرك WebView)
        s.userAgentString = if (desktop) DESKTOP_UA_TEMPLATE.format(chromeFull)
        else defaultUa
            .replace("; wv)", ")")
            .replace("; wv", "")
            .replace(Regex("Version/\\d+(\\.\\d+)* "), "")

        // 2) حذف ترويسة X-Requested-With
        if (WebViewFeature.isFeatureSupported(WebViewFeature.REQUESTED_WITH_HEADER_ALLOW_LIST)) {
            WebSettingsCompat.setRequestedWithHeaderOriginAllowList(s, emptySet())
        }

        // 3) Client Hints بعلامة Google Chrome بدل Android WebView
        if (WebViewFeature.isFeatureSupported(WebViewFeature.USER_AGENT_METADATA)) {
            try {
                val brands = listOf(
                    brand("Google Chrome", chromeMajor, chromeFull),
                    brand("Chromium", chromeMajor, chromeFull),
                    brand("Not_A Brand", "24", "24.0.0.0")
                )
                val meta = UserAgentMetadata.Builder()
                    .setBrandVersionList(brands)
                    .setFullVersion(chromeFull)
                    .setPlatform(if (desktop) "Windows" else "Android")
                    .setPlatformVersion(if (desktop) "15.0.0" else Build.VERSION.RELEASE)
                    .setModel(if (desktop) "" else Build.MODEL)
                    .setMobile(!desktop)
                    .build()
                WebSettingsCompat.setUserAgentMetadata(s, meta)
            } catch (_: Throwable) {
                // إصدار WebView قديم: نكتفي بالخطوتين الأولى والثانية
            }
        }
    }

    private fun brand(name: String, major: String, full: String) =
        UserAgentMetadata.BrandVersion.Builder()
            .setBrand(name).setMajorVersion(major).setFullVersion(full).build()

    /** هل هذه صفحة «Impossible de vous connecter / Couldn't sign you in»؟ */
    fun isSignInRejected(url: String?): Boolean {
        if (url == null || !url.contains("accounts.google.com")) return false
        return url.contains("/rejected") || url.contains("disallowed_useragent") ||
            url.contains("signin/rejected")
    }
}
