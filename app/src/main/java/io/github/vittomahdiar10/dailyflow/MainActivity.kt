package io.github.vittomahdiar10.dailyflow

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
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
import androidx.annotation.RequiresApi
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsControllerCompat

class MainActivity : AppCompatActivity() {

    companion object {
        private const val APP_URL = "https://vittomahdiar10-afk.github.io/daily-flow-apk/"
    }

    private lateinit var webView: WebView
    private var filePathCallback: ValueCallback<Array<Uri>>? = null
    private var showingErrorPage = false
    private var clearHistoryOnNextLoad = false

    private val filePickerLauncher =
        registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
            val results = if (uri != null) arrayOf(uri) else null
            filePathCallback?.onReceiveValue(results)
            filePathCallback = null
        }

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (::webView.isInitialized) {
                webView.evaluateJavascript(
                    "if(typeof window.__onNativeNotificationPermission==='function'){window.__onNativeNotificationPermission(${if (granted) "true" else "false"});}",
                    null
                )
            }
        }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // ثبت کانال‌های اعلان برنامه و درخواست مجوز نوتیفیکیشن در اندروید ۱۳ به بالا
        ReminderScheduler.createNotificationChannels(this)
        requestNotificationPermissionIfNeeded()

        // فعال‌سازی تمام‌صفحه شفاف واقعی (True Edge-to-Edge) بدون هیچ نوار سفید یا مشکی
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
        }

        webView = WebView(this).apply {
            setBackgroundColor(Color.parseColor("#0b1012"))
            overScrollMode = WebView.OVER_SCROLL_NEVER
            isVerticalScrollBarEnabled = false
            isHorizontalScrollBarEnabled = false
        }
        setContentView(webView)

        val settings = webView.settings
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.databaseEnabled = true
        settings.allowFileAccess = true
        settings.allowContentAccess = true
        settings.mediaPlaybackRequiresUserGesture = false
        settings.useWideViewPort = true
        settings.loadWithOverviewMode = true
        settings.cacheMode = WebSettings.LOAD_CACHE_ELSE_NETWORK

        webView.addJavascriptInterface(NativeBridge(), "AndroidNative")

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean {
                val url = request?.url?.toString() ?: return false
                if (url.startsWith("https://vittomahdiar10-afk.github.io/")) {
                    return false
                }
                return try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                    true
                } catch (e: Exception) {
                    false
                }
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                if (!showingErrorPage && url != null && url.startsWith(APP_URL)) {
                    view?.settings?.cacheMode = WebSettings.LOAD_CACHE_ELSE_NETWORK
                    if (clearHistoryOnNextLoad) {
                        clearHistoryOnNextLoad = false
                        view?.clearHistory()
                    }
                }
            }

            @RequiresApi(Build.VERSION_CODES.M)
            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?
            ) {
                if (request?.isForMainFrame == true) {
                    val code = error?.errorCode ?: -1
                    val desc = error?.description?.toString() ?: "ERR_CONNECTION_FAILED"
                    showGlassOfflineError(view, "$desc ($code)")
                }
            }

            @Suppress("DEPRECATION")
            override fun onReceivedError(
                view: WebView?,
                errorCode: Int,
                description: String?,
                failingUrl: String?
            ) {
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
                    val desc = description ?: "ERR_CONNECTION_FAILED"
                    showGlassOfflineError(view, "$desc ($errorCode)")
                }
            }

            @RequiresApi(Build.VERSION_CODES.M)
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
                    val wantsJson = acceptTypes.any {
                        it.contains("json", ignoreCase = true) || it.contains("text", ignoreCase = true)
                    }
                    filePickerLauncher.launch(if (wantsJson) "*/*" else "image/*")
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
            webView.loadUrl(APP_URL)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val channelId = intent.getStringExtra(ReminderScheduler.EXTRA_CHANNEL_ID) ?: return
        if (::webView.isInitialized && channelId == ReminderScheduler.CHANNEL_FOCUS) {
            webView.evaluateJavascript(
                "if(typeof window.__onNativeNotificationOpen==='function'){window.__onNativeNotificationOpen('focus');}",
                null
            )
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        webView.saveState(outState)
    }

    private fun showGlassOfflineError(view: WebView?, errorDetail: String) {
        if (showingErrorPage) return
        showingErrorPage = true
        view?.stopLoading()
        val html = buildGlassErrorHtml(errorDetail)
        view?.loadDataWithBaseURL(APP_URL, html, "text/html", "UTF-8", null)
    }

    private fun buildGlassErrorHtml(errorDetail: String): String {
        val safeDetail = errorDetail
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")

        return """
            <!DOCTYPE html>
            <html lang="fa" dir="rtl">
            <head>
              <meta charset="UTF-8" />
              <meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=1.0, user-scalable=no, viewport-fit=cover" />
              <title>Daily Flow — عدم اتصال</title>
              <style>
                * { box-sizing: border-box; -webkit-tap-highlight-color: transparent; }
                html, body {
                  margin: 0;
                  padding: 0;
                  width: 100%;
                  height: 100%;
                  background: #0b1012;
                  color: #f4f7f7;
                  font-family: 'Vazirmatn', 'Tahoma', system-ui, -apple-system, sans-serif;
                  display: flex;
                  align-items: center;
                  justify-content: center;
                  overflow: hidden;
                }
                .ambient {
                  position: fixed;
                  inset: 0;
                  pointer-events: none;
                  background:
                    radial-gradient(circle at 20% 18%, rgba(127, 213, 216, 0.14) 0%, transparent 45%),
                    radial-gradient(circle at 82% 80%, rgba(78, 190, 194, 0.10) 0%, transparent 48%);
                }
                .glass-card {
                  position: relative;
                  z-index: 2;
                  width: min(90vw, 370px);
                  padding: 28px 22px 24px;
                  border-radius: 28px;
                  background: linear-gradient(180deg, rgba(23, 32, 35, 0.94) 0%, rgba(15, 21, 23, 0.98) 100%);
                  border: 1px solid rgba(255, 255, 255, 0.11);
                  box-shadow: 0 22px 50px rgba(0, 0, 0, 0.55), inset 0 1px 0 rgba(255, 255, 255, 0.14);
                  text-align: center;
                  animation: cardIn 0.42s cubic-bezier(0.22, 1, 0.36, 1) both;
                }
                @keyframes cardIn {
                  from { opacity: 0; transform: translate3d(0, 16px, 0) scale(0.96); }
                  to { opacity: 1; transform: translate3d(0, 0, 0) scale(1); }
                }
                .icon-wrap {
                  width: 68px;
                  height: 68px;
                  margin: 0 auto 16px;
                  border-radius: 22px;
                  background: rgba(127, 213, 216, 0.14);
                  border: 1px solid rgba(127, 213, 216, 0.34);
                  display: flex;
                  align-items: center;
                  justify-content: center;
                  font-size: 30px;
                  box-shadow: 0 10px 26px rgba(127, 213, 216, 0.16);
                }
                h1 {
                  margin: 0 0 8px;
                  font-size: 17px;
                  font-weight: 800;
                  color: #ffffff;
                }
                p {
                  margin: 0 0 16px;
                  font-size: 12.5px;
                  line-height: 1.75;
                  color: #93a3a5;
                }
                .err-pill {
                  display: inline-block;
                  direction: ltr;
                  font-family: monospace;
                  font-size: 10.5px;
                  color: #7fd5d8;
                  background: rgba(127, 213, 216, 0.1);
                  border: 1px solid rgba(127, 213, 216, 0.22);
                  padding: 4px 10px;
                  border-radius: 999px;
                  margin-bottom: 18px;
                }
                .actions {
                  display: flex;
                  flex-direction: column;
                  gap: 9px;
                }
                button {
                  width: 100%;
                  border: none;
                  border-radius: 16px;
                  padding: 12px 16px;
                  font-family: inherit;
                  font-size: 13px;
                  font-weight: 800;
                  cursor: pointer;
                  transition: transform 0.16s ease, opacity 0.16s ease;
                }
                button:active {
                  transform: scale(0.96);
                }
                .btn-primary {
                  background: linear-gradient(135deg, #7fd5d8 0%, #4ebec2 100%);
                  color: #0b1617;
                  box-shadow: 0 8px 22px rgba(127, 213, 216, 0.28);
                }
                .btn-secondary {
                  background: rgba(255, 255, 255, 0.07);
                  color: #e2e8f0;
                  border: 1px solid rgba(255, 255, 255, 0.1);
                  font-weight: 700;
                }
              </style>
            </head>
            <body>
              <div class="ambient"></div>
              <div class="glass-card">
                <div class="icon-wrap">📡</div>
                <h1>اتصال به شبکه برقرار نشد</h1>
                <p>
                  برای دریافت اولیه یا بررسی نسخه جدید، وضعیت اینترنت یا VPN گوشی را بررسی کنید.
                  تمام کارها و یادداشت‌های شما کاملاً محفوظ هستند.
                </p>
                <div class="err-pill">$safeDetail</div>
                <div class="actions">
                  <button class="btn-primary" onclick="retryLoad()">🔄 تلاش مجدد</button>
                  <button class="btn-secondary" onclick="tryOfflineCache()">⚡ تلاش برای ورود آفلاین</button>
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

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    inner class NativeBridge {
        @JavascriptInterface
        fun reloadApp() {
            runOnUiThread {
                showingErrorPage = false
                clearHistoryOnNextLoad = true
                webView.settings.cacheMode = WebSettings.LOAD_CACHE_ELSE_NETWORK
                webView.loadUrl(APP_URL)
            }
        }

        @JavascriptInterface
        fun loadOfflineCache() {
            runOnUiThread {
                showingErrorPage = false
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
                val controller = WindowInsetsControllerCompat(window, window.decorView)
                controller.isAppearanceLightStatusBars = isLight
                controller.isAppearanceLightNavigationBars = isLight
                webView.setBackgroundColor(
                    Color.parseColor(if (isLight) "#eef3f5" else "#0b1012")
                )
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
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                ContextCompat.checkSelfPermission(
                    this@MainActivity,
                    Manifest.permission.POST_NOTIFICATIONS
                ) == PackageManager.PERMISSION_GRANTED
            } else {
                true
            }
        }

        @JavascriptInterface
        fun requestNotificationPermission() {
            runOnUiThread {
                requestNotificationPermissionIfNeeded()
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