package io.github.vittomahdiar10.dailyflow

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import kotlin.math.max
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity() {

    companion object {
        private const val APP_URL = "https://vittomahdiar10-afk.github.io/daily-flow-apk/"
        private const val APP_HOST_PREFIX = "https://vittomahdiar10-afk.github.io/"
        private const val PREFS_UI = "daily_flow_native_ui_v2"
        private const val KEY_THEME_IS_LIGHT = "theme_is_light"
        private const val KEY_THEME_BG_HEX = "theme_bg_hex"
        private const val DEFAULT_LIGHT_BG = "#F6F5F2"
        private const val DEFAULT_DARK_BG = "#12171D"
    }

    private lateinit var webView: WebView
    private var filePathCallback: ValueCallback<Array<Uri>>? = null
    private var showingErrorPage = false
    private var clearHistoryOnNextLoad = false
    private var isMainPageLoaded = false
    private var forceOfflineCacheLoad = false

    private var currentIsLight = true
    private var currentBgHex = DEFAULT_LIGHT_BG
    private var lastNotifPermissionGranted = true

    private var lastInsetTopCss = 0
    private var lastInsetBottomCss = 0
    private var lastInsetImeCss = 0

    private var pendingNotificationChannel: String? = null

    private val filePickerLauncher =
        registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
            val results = if (uri != null) arrayOf(uri) else null
            filePathCallback?.onReceiveValue(results)
            filePathCallback = null
        }

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            lastNotifPermissionGranted = granted
            notifyWebNotificationPermission(granted)
        }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // بازیابی آخرین تم کاربر پیش از ساخت WebView برای حذف کامل فلش لحظه شروع
        loadPersistedThemePreferences()
        lastNotifPermissionGranted = checkNotificationPermission()
        pendingNotificationChannel = mapNotificationChannelFromIntent(intent)

        // ثبت کانال‌های اعلان بومی و درخواست مجوز اولیه روی اندروید ۱۳ به بالا
        ReminderScheduler.createNotificationChannels(this)
        requestNotificationPermissionIfNeeded(fromUserAction = false)

        // فعال‌سازی Edge-to-Edge شفاف واقعی (نوار وضعیت و نوار ژست کاملاً شفاف)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        @Suppress("DEPRECATION")
        run {
            window.statusBarColor = Color.TRANSPARENT
            window.navigationBarColor = Color.TRANSPARENT
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
        }

        val initialBgColor = safeParseColor(currentBgHex, currentIsLight)
        window.decorView.setBackgroundColor(initialBgColor)
        applySystemBarAppearance(currentIsLight)

        webView = WebView(this).apply {
            setBackgroundColor(initialBgColor)
            overScrollMode = WebView.OVER_SCROLL_NEVER
            isVerticalScrollBarEnabled = false
            isHorizontalScrollBarEnabled = false
            isHapticFeedbackEnabled = true
        }
        setContentView(webView)

        configureWebViewSettings(webView.settings)
        setupWindowInsetsBridge()
        webView.addJavascriptInterface(NativeBridge(), "AndroidNative")

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean {
                val url = request?.url?.toString() ?: return false
                if (url.startsWith(APP_HOST_PREFIX)) {
                    return false
                }
                return try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                    true
                } catch (e: Exception) {
                    false
                }
            }

            override fun onPageCommitVisible(view: WebView?, url: String?) {
                super.onPageCommitVisible(view, url)
                if (!showingErrorPage && url != null && url.startsWith(APP_URL)) {
                    dispatchNativeInsetsToWeb()
                }
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                if (!showingErrorPage && url != null && url.startsWith(APP_URL)) {
                    isMainPageLoaded = true
                    forceOfflineCacheLoad = false
                    view?.settings?.cacheMode = resolveSmartCacheMode()
                    if (clearHistoryOnNextLoad) {
                        clearHistoryOnNextLoad = false
                        view?.clearHistory()
                    }
                    dispatchNativeInsetsToWeb()
                    flushPendingNotificationChannel()
                }
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?
            ) {
                if (request?.isForMainFrame == true) {
                    val code = error?.errorCode ?: -1
                    val desc = error?.description?.toString() ?: "ERR_CONNECTION_FAILED"
                    // اگر به دلیل قطعی شبکه خطا خورد و هنوز کش آفلاین تست نشده، ابتدا کش محلی را امتحان کن
                    if (!forceOfflineCacheLoad && !isNetworkAvailable()) {
                        forceOfflineCacheLoad = true
                        view?.settings?.cacheMode = WebSettings.LOAD_CACHE_ELSE_NETWORK
                        view?.loadUrl(APP_URL)
                        return
                    }
                    showGlassOfflineError(view, "$desc ($code)")
                }
            }

            override fun onReceivedHttpError(
                view: WebView?,
                request: WebResourceRequest?,
                errorResponse: WebResourceResponse?
            ) {
                val statusCode = errorResponse?.statusCode ?: 200
                if (request?.isForMainFrame == true && statusCode >= 500) {
                    showGlassOfflineError(view, "HTTP $statusCode")
                }
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(
                webView: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>?,
                fileChooserParams: FileChooserParams?
            ): Boolean {
                this@MainActivity.filePathCallback?.onReceiveValue(null)
                this@MainActivity.filePathCallback = filePathCallback
                return try {
                    val acceptTypes = fileChooserParams?.acceptTypes ?: emptyArray()
                    val wantsDocument = acceptTypes.any {
                        it.contains("json", ignoreCase = true) ||
                            it.contains("text", ignoreCase = true) ||
                            it == "*/*"
                    }
                    val wantsImage = acceptTypes.any { it.contains("image", ignoreCase = true) }
                    val mimeFilter = when {
                        wantsDocument -> "*/*"
                        wantsImage -> "image/*"
                        else -> "*/*"
                    }
                    filePickerLauncher.launch(mimeFilter)
                    true
                } catch (e: Exception) {
                    this@MainActivity.filePathCallback = null
                    false
                }
            }
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (showingErrorPage) {
                    finish()
                    return
                }
                webView.evaluateJavascript(
                    "(function(){ return typeof window.__handleNativeBack === 'function' ? window.__handleNativeBack() : false; })();"
                ) { result ->
                    if (result != "true") {
                        finish()
                    }
                }
            }
        })

        if (savedInstanceState != null) {
            webView.restoreState(savedInstanceState)
        } else {
            webView.settings.cacheMode = resolveSmartCacheMode()
            webView.loadUrl(APP_URL)
        }
    }

    override fun onResume() {
        super.onResume()
        if (::webView.isInitialized) {
            webView.onResume()
            webView.resumeTimers()
            if (!showingErrorPage) {
                webView.settings.cacheMode = resolveSmartCacheMode()
            }
            ViewCompat.requestApplyInsets(webView)
        }
        // اگر کاربر از تنظیمات سیستم مجوز نوتیفیکیشن را تغییر داده، بلافاصله به لایه وب اطلاع بده
        val nowGranted = checkNotificationPermission()
        if (nowGranted != lastNotifPermissionGranted) {
            lastNotifPermissionGranted = nowGranted
            notifyWebNotificationPermission(nowGranted)
        }
    }

    override fun onPause() {
        if (::webView.isInitialized) {
            webView.onPause()
        }
        super.onPause()
    }

    override fun onDestroy() {
        filePathCallback?.onReceiveValue(null)
        filePathCallback = null
        if (::webView.isInitialized) {
            (webView.parent as? ViewGroup)?.removeView(webView)
            webView.removeJavascriptInterface("AndroidNative")
            webView.stopLoading()
            webView.webChromeClient = null
            webView.destroy()
        }
        super.onDestroy()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val mappedChannel = mapNotificationChannelFromIntent(intent) ?: return
        pendingNotificationChannel = mappedChannel
        if (isMainPageLoaded && !showingErrorPage) {
            flushPendingNotificationChannel()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (::webView.isInitialized) {
            webView.saveState(outState)
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun configureWebViewSettings(settings: WebSettings) {
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.databaseEnabled = true
        settings.allowFileAccess = true
        settings.allowContentAccess = true
        settings.mediaPlaybackRequiresUserGesture = false
        settings.useWideViewPort = true
        settings.loadWithOverviewMode = true
        settings.textZoom = 100
        settings.builtInZoomControls = false
        settings.displayZoomControls = false
        settings.cacheMode = resolveSmartCacheMode()
    }

    private fun setupWindowInsetsBridge() {
        ViewCompat.setOnApplyWindowInsetsListener(webView) { _, windowInsets ->
            val barsAndCutout = windowInsets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            val imeInsets = windowInsets.getInsets(WindowInsetsCompat.Type.ime())
            val density = max(1f, resources.displayMetrics.density)

            val topCss = (barsAndCutout.top / density).roundToInt().coerceAtLeast(0)
            val bottomCss = (barsAndCutout.bottom / density).roundToInt().coerceAtLeast(0)
            val imeVisibleHeightPx = (imeInsets.bottom - barsAndCutout.bottom).coerceAtLeast(0)
            val imeCss = if (imeInsets.bottom > barsAndCutout.bottom) {
                (imeInsets.bottom / density).roundToInt().coerceAtLeast(0)
            } else {
                (imeVisibleHeightPx / density).roundToInt().coerceAtLeast(0)
            }

            val changed =
                topCss != lastInsetTopCss ||
                    bottomCss != lastInsetBottomCss ||
                    imeCss != lastInsetImeCss

            lastInsetTopCss = topCss
            lastInsetBottomCss = bottomCss
            lastInsetImeCss = imeCss

            if (changed && !showingErrorPage) {
                dispatchNativeInsetsToWeb()
            }
            windowInsets
        }
        ViewCompat.requestApplyInsets(webView)
    }

    private fun dispatchNativeInsetsToWeb() {
        if (!::webView.isInitialized || showingErrorPage) return
        val top = lastInsetTopCss
        val bottom = lastInsetBottomCss
        val ime = lastInsetImeCss
        val script =
            "(function(){window.__dfInitialNativeInsets={top:$top,bottom:$bottom,ime:$ime};" +
                "if(typeof window.__applyNativeInsets==='function'){window.__applyNativeInsets($top,$bottom,$ime);}})();"
        webView.evaluateJavascript(script, null)
    }

    private fun mapNotificationChannelFromIntent(intent: Intent?): String? {
        val rawChannel = intent?.getStringExtra(ReminderScheduler.EXTRA_CHANNEL_ID) ?: return null
        return when (rawChannel) {
            ReminderScheduler.CHANNEL_FOCUS -> "focus"
            ReminderScheduler.CHANNEL_DAILY -> "daily"
            ReminderScheduler.CHANNEL_TASKS -> "tasks"
            else -> null
        }
    }

    private fun flushPendingNotificationChannel() {
        val channel = pendingNotificationChannel ?: return
        if (!::webView.isInitialized || showingErrorPage) return
        pendingNotificationChannel = null
        val script =
            "(function(){window.__dfPendingNotificationChannel='$channel';" +
                "if(typeof window.__onNativeNotificationOpen==='function'){" +
                "window.__onNativeNotificationOpen('$channel');" +
                "window.__dfPendingNotificationChannel=null;}})();"
        webView.evaluateJavascript(script, null)
    }

    private fun isNetworkAvailable(): Boolean {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return true
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    private fun resolveSmartCacheMode(): Int {
        // آنلاین: LOAD_DEFAULT تا Service Worker اتمی (sw.js) و version.json بدون تداخل کش WebView کار کنند
        // آفلاین: LOAD_CACHE_ELSE_NETWORK برای اجرای تضمینی حتی در صورت نبود اینترنت
        return if (isNetworkAvailable()) {
            WebSettings.LOAD_DEFAULT
        } else {
            WebSettings.LOAD_CACHE_ELSE_NETWORK
        }
    }

    private fun loadPersistedThemePreferences() {
        val prefs = getSharedPreferences(PREFS_UI, Context.MODE_PRIVATE)
        val systemNight =
            (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        val defaultLight = !systemNight
        currentIsLight = prefs.getBoolean(KEY_THEME_IS_LIGHT, defaultLight)
        val fallbackHex = if (currentIsLight) DEFAULT_LIGHT_BG else DEFAULT_DARK_BG
        currentBgHex = prefs.getString(KEY_THEME_BG_HEX, fallbackHex) ?: fallbackHex
    }

    private fun persistAndApplyTheme(isLight: Boolean, bgHex: String?) {
        val fallbackHex = if (isLight) DEFAULT_LIGHT_BG else DEFAULT_DARK_BG
        val resolvedHex = sanitizeHexColor(bgHex, fallbackHex)
        currentIsLight = isLight
        currentBgHex = resolvedHex

        getSharedPreferences(PREFS_UI, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_THEME_IS_LIGHT, isLight)
            .putString(KEY_THEME_BG_HEX, resolvedHex)
            .apply()

        val colorInt = safeParseColor(resolvedHex, isLight)
        applySystemBarAppearance(isLight)
        window.decorView.setBackgroundColor(colorInt)
        if (::webView.isInitialized) {
            webView.setBackgroundColor(colorInt)
        }
    }

    private fun applySystemBarAppearance(isLight: Boolean) {
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.isAppearanceLightStatusBars = isLight
        controller.isAppearanceLightNavigationBars = isLight
    }

    private fun sanitizeHexColor(rawHex: String?, fallback: String): String {
        val clean = rawHex?.trim().orEmpty()
        return if (Regex("^#[0-9A-Fa-f]{6}$").matches(clean)) clean else fallback
    }

    private fun safeParseColor(hex: String, isLight: Boolean): Int {
        return try {
            Color.parseColor(hex)
        } catch (e: Exception) {
            Color.parseColor(if (isLight) DEFAULT_LIGHT_BG else DEFAULT_DARK_BG)
        }
    }

    private fun checkNotificationPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    private fun notifyWebNotificationPermission(granted: Boolean) {
        if (!::webView.isInitialized || showingErrorPage) return
        webView.evaluateJavascript(
            "if(typeof window.__onNativeNotificationPermission==='function'){window.__onNativeNotificationPermission(${if (granted) "true" else "false"});}",
            null
        )
    }

    private fun requestNotificationPermissionIfNeeded(fromUserAction: Boolean) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = checkNotificationPermission()
            if (!granted) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else if (fromUserAction) {
                notifyWebNotificationPermission(true)
            }
        } else if (fromUserAction) {
            notifyWebNotificationPermission(true)
        }
    }

    private fun showGlassOfflineError(view: WebView?, errorDetail: String) {
        if (showingErrorPage) return
        showingErrorPage = true
        isMainPageLoaded = false
        view?.stopLoading()
        val html = buildGlassErrorHtml(errorDetail)
        view?.loadDataWithBaseURL(APP_URL, html, "text/html", "UTF-8", null)
    }

    private fun buildGlassErrorHtml(errorDetail: String): String {
        val safeDetail = errorDetail
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")

        val isLight = currentIsLight
        val bg = if (isLight) "#F3F2EE" else currentBgHex
        val cardBg = if (isLight) "#FFFFFF" else "#1B222C"
        val cardBorder = if (isLight) "rgba(24, 24, 27, 0.08)" else "rgba(255, 255, 255, 0.10)"
        val textMain = if (isLight) "#18181B" else "#F1F5F9"
        val textMuted = if (isLight) "#71717A" else "#94A3B4"
        val accent = if (isLight) "#0F766E" else "#4FD1C5"
        val accentSoft = if (isLight) "rgba(15, 118, 110, 0.10)" else "rgba(79, 209, 197, 0.14)"
        val accentBorder = if (isLight) "rgba(15, 118, 110, 0.24)" else "rgba(79, 209, 197, 0.30)"
        val primaryBtnBg = if (isLight) "#18181B" else "#F4F5F7"
        val primaryBtnText = if (isLight) "#FFFFFF" else "#111317"
        val secBtnBg = if (isLight) "rgba(24, 24, 27, 0.05)" else "rgba(255, 255, 255, 0.07)"
        val secBtnBorder = if (isLight) "rgba(24, 24, 27, 0.09)" else "rgba(255, 255, 255, 0.12)"
        val cardShadow = if (isLight) {
            "0 14px 36px -14px rgba(24, 24, 27, 0.16)"
        } else {
            "0 22px 48px -12px rgba(0, 0, 0, 0.56)"
        }

        return """
            <!DOCTYPE html>
            <html lang="fa" dir="rtl">
            <head>
              <meta charset="UTF-8" />
              <meta name="viewport" content="width=device-width, initial-scale=1, viewport-fit=cover" />
              <title>Daily Flow — حالت آفلاین</title>
              <style>
                * { box-sizing: border-box; -webkit-tap-highlight-color: transparent; }
                html, body {
                  margin: 0;
                  padding: 0;
                  width: 100%;
                  min-height: 100dvh;
                  background: $bg;
                  color: $textMain;
                  font-family: 'Vazirmatn', system-ui, -apple-system, sans-serif;
                  display: flex;
                  align-items: center;
                  justify-content: center;
                  padding: calc(20px + env(safe-area-inset-top, 0px)) 16px calc(20px + env(safe-area-inset-bottom, 0px));
                  overscroll-behavior: none;
                }
                .glass-card {
                  width: min(92vw, 360px);
                  padding: 26px 20px 22px;
                  border-radius: 22px;
                  background: $cardBg;
                  border: 1px solid $cardBorder;
                  box-shadow: $cardShadow;
                  text-align: center;
                }
                .icon-wrap {
                  width: 56px;
                  height: 56px;
                  margin: 0 auto 14px;
                  border-radius: 16px;
                  background: $accentSoft;
                  border: 1px solid $accentBorder;
                  color: $accent;
                  display: flex;
                  align-items: center;
                  justify-content: center;
                }
                h1 {
                  margin: 0 0 8px;
                  font-size: 16px;
                  font-weight: 700;
                  color: $textMain;
                }
                p {
                  margin: 0 0 14px;
                  font-size: 12.5px;
                  line-height: 1.7;
                  color: $textMuted;
                }
                .err-pill {
                  display: inline-block;
                  direction: ltr;
                  font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
                  font-size: 10.5px;
                  color: $accent;
                  background: $accentSoft;
                  border: 1px solid $accentBorder;
                  padding: 4px 10px;
                  border-radius: 10px;
                  margin-bottom: 18px;
                  max-width: 100%;
                  overflow: hidden;
                  text-overflow: ellipsis;
                }
                .actions {
                  display: flex;
                  flex-direction: column;
                  gap: 8px;
                }
                button {
                  width: 100%;
                  border: none;
                  border-radius: 12px;
                  padding: 12px 16px;
                  font-family: inherit;
                  font-size: 13px;
                  font-weight: 600;
                  cursor: pointer;
                  touch-action: manipulation;
                  user-select: none;
                  -webkit-user-select: none;
                  transition: transform 120ms cubic-bezier(0.23, 1, 0.32, 1), opacity 120ms ease;
                }
                button:active {
                  transform: scale(0.97);
                }
                .btn-primary {
                  background: $primaryBtnBg;
                  color: $primaryBtnText;
                }
                .btn-secondary {
                  background: $secBtnBg;
                  color: $textMain;
                  border: 1px solid $secBtnBorder;
                }
              </style>
            </head>
            <body>
              <div class="glass-card">
                <div class="icon-wrap" aria-hidden="true">
                  <svg width="26" height="26" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.9" stroke-linecap="round" stroke-linejoin="round">
                    <path d="M2 8.82a15 15 0 0 1 4.17-2.65" />
                    <path d="M10.66 5c4.01-.36 8.14.9 11.34 3.76" />
                    <path d="M16.85 11.25a10 10 0 0 1 2.22 1.68" />
                    <path d="M5 12.86a10 10 0 0 1 5.17-2.69" />
                    <path d="M8.53 16.11a6 6 0 0 1 6.95 0" />
                    <path d="M12 20h.01" />
                    <path d="M2 2l20 20" />
                  </svg>
                </div>
                <h1>اتصال به شبکه برقرار نشد</h1>
                <p>
                  برای دریافت اولیه یا بررسی نسخه جدید، وضعیت اینترنت یا VPN گوشی را بررسی کنید.
                  تمام کارها و یادداشت‌های شما کاملاً محفوظ هستند.
                </p>
                <div class="err-pill">$safeDetail</div>
                <div class="actions">
                  <button class="btn-primary" onclick="retryLoad()">تلاش مجدد</button>
                  <button class="btn-secondary" onclick="tryOfflineCache()">ورود از حافظه آفلاین</button>
                </div>
              </div>
              <script>
                function retryLoad() {
                  if (window.AndroidNative && typeof window.AndroidNative.reloadApp === 'function') {
                    window.AndroidNative.reloadApp();
                  } else {
                    window.location.href = '$APP_URL';
                  }
                }
                function tryOfflineCache() {
                  if (window.AndroidNative && typeof window.AndroidNative.loadOfflineCache === 'function') {
                    window.AndroidNative.loadOfflineCache();
                  } else {
                    window.location.href = '$APP_URL';
                  }
                }
              </script>
            </body>
            </html>
        """.trimIndent()
    }

    inner class NativeBridge {
        @JavascriptInterface
        fun reloadApp() {
            runOnUiThread {
                showingErrorPage = false
                forceOfflineCacheLoad = false
                clearHistoryOnNextLoad = true
                webView.settings.cacheMode = resolveSmartCacheMode()
                webView.loadUrl(APP_URL)
            }
        }

        @JavascriptInterface
        fun loadOfflineCache() {
            runOnUiThread {
                showingErrorPage = false
                forceOfflineCacheLoad = true
                clearHistoryOnNextLoad = true
                webView.settings.cacheMode = WebSettings.LOAD_CACHE_ONLY
                webView.loadUrl(APP_URL)
            }
        }

        @JavascriptInterface
        fun clearWebCache() {
            runOnUiThread {
                try {
                    webView.clearCache(true)
                } catch (e: Exception) {}
            }
        }

        @JavascriptInterface
        fun setSystemBarTheme(isLight: Boolean) {
            runOnUiThread {
                persistAndApplyTheme(isLight, null)
            }
        }

        @JavascriptInterface
        fun setSystemBarThemeWithColor(isLight: Boolean, bgHex: String) {
            runOnUiThread {
                persistAndApplyTheme(isLight, bgHex)
            }
        }

        @JavascriptInterface
        fun shareBackupText(fileName: String, jsonContent: String) {
            runOnUiThread {
                try {
                    val sendIntent = Intent(Intent.ACTION_SEND).apply {
                        type = "application/json"
                        putExtra(Intent.EXTRA_SUBJECT, fileName)
                        putExtra(Intent.EXTRA_TEXT, jsonContent)
                    }
                    startActivity(Intent.createChooser(sendIntent, "ذخیره یا ارسال پشتیبان"))
                } catch (e: Exception) {}
            }
        }

        @JavascriptInterface
        fun hasNotificationPermission(): Boolean {
            return checkNotificationPermission()
        }

        @JavascriptInterface
        fun requestNotificationPermission() {
            runOnUiThread {
                requestNotificationPermissionIfNeeded(fromUserAction = true)
            }
        }

        @JavascriptInterface
        fun canScheduleExactAlarms(): Boolean {
            return ReminderScheduler.canScheduleExactAlarms(this@MainActivity)
        }

        @JavascriptInterface
        fun openNotificationSettings() {
            runOnUiThread {
                try {
                    val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                            putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                        }
                    } else {
                        Intent(
                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.parse("package:$packageName")
                        )
                    }
                    startActivity(intent)
                } catch (e: Exception) {}
            }
        }

        @JavascriptInterface
        fun openExactAlarmSettings() {
            runOnUiThread {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    try {
                        val intent = Intent(
                            Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                            Uri.parse("package:$packageName")
                        )
                        startActivity(intent)
                    } catch (e: Exception) {}
                }
            }
        }

        @JavascriptInterface
        fun showInstantNotification(idKey: String, title: String, body: String, channelId: String): Boolean {
            return ReminderScheduler.showNotificationNow(
                context = this@MainActivity,
                idKey = idKey,
                title = title,
                body = body,
                channelId = channelId
            )
        }

        @JavascriptInterface
        fun scheduleNotification(
            idKey: String,
            triggerAtMillis: Long,
            title: String,
            body: String,
            channelId: String,
            repeatDaily: Boolean
        ): Boolean {
            return ReminderScheduler.scheduleAlarm(
                context = this@MainActivity,
                idKey = idKey,
                triggerAtMillis = triggerAtMillis,
                title = title,
                body = body,
                channelId = channelId,
                repeatDaily = repeatDaily
            )
        }

        @JavascriptInterface
        fun cancelNotification(idKey: String) {
            ReminderScheduler.cancelAlarm(this@MainActivity, idKey)
        }

        @JavascriptInterface
        fun cancelNotificationsByPrefix(prefix: String) {
            ReminderScheduler.cancelByPrefix(this@MainActivity, prefix)
        }
    }
}
