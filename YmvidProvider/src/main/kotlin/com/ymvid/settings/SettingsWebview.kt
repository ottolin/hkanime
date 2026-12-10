package com.ymvid.settings

import android.annotation.SuppressLint
import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowInsets
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import com.ymvid.YmvidParser
import com.ymvid.YmvidProvider
import com.ymvid.settings.SettingsTheme.dp

/**
 * Full-screen WebView dialog for signing into ymvid.com and saving account cookies
 * (X-AUTH-TOKEN, JSESSIONID, browser-code-v1) for uninterrupted full-length playback.
 */
@SuppressLint("SetJavaScriptEnabled")
internal object SettingsWebView {

    private const val TAG = "YmvidLoginWebView"

    internal const val LOGIN_USER_AGENT =
        "Mozilla/5.0 (Linux; Android 12; Pixel 6) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"

    private const val LOGIN_HELPER_JS = """
(function() {
  if (window.__ymvidHelperInstalled) return;
  window.__ymvidHelperInstalled = true;

  // 1. Prevent Android TV keyboard auto-caps/autocorrect and trim non-password fields
  var inputs = document.querySelectorAll('input');
  for (var i = 0; i < inputs.length; i++) {
    var inp = inputs[i];
    inp.setAttribute('autocapitalize', 'off');
    inp.setAttribute('autocorrect', 'off');
    inp.setAttribute('spellcheck', 'false');
    if (inp.type !== 'password') {
      inp.addEventListener('blur', function() {
        if (this.value) this.value = this.value.trim();
      });
    } else if (!inp.dataset.ymvidToggleAdded) {
      inp.dataset.ymvidToggleAdded = '1';
      var parent = inp.parentElement;
      if (parent) {
        if (getComputedStyle(parent).position === 'static') {
          parent.style.position = 'relative';
        }
        var btn = document.createElement('button');
        btn.type = 'button';
        btn.textContent = '👁';
        btn.style.cssText = 'position:absolute;right:8px;top:50%;transform:translateY(-50%);background:#1E293B;color:#F8FAFC;border:1px solid #475569;border-radius:6px;padding:4px 8px;font-size:13px;z-index:10;cursor:pointer;';
        (function(targetInput, toggleBtn) {
          toggleBtn.addEventListener('click', function(e) {
            e.preventDefault();
            e.stopPropagation();
            if (targetInput.type === 'password') {
              targetInput.type = 'text';
              toggleBtn.textContent = '🙈';
            } else {
              targetInput.type = 'password';
              toggleBtn.textContent = '👁';
            }
          });
        })(inp, btn);
        parent.appendChild(btn);
      }
    }
  }

  // 2. Observe /login, /register, /send XHR responses so Android TV shows exact error reasons
  var origOpen = XMLHttpRequest.prototype.open;
  var origSend = XMLHttpRequest.prototype.send;
  XMLHttpRequest.prototype.open = function(method, url) {
    this.__ymvidUrl = String(url || '');
    return origOpen.apply(this, arguments);
  };
  XMLHttpRequest.prototype.send = function() {
    var xhr = this;
    var url = xhr.__ymvidUrl || '';
    if (url.indexOf('/login') !== -1 || url.indexOf('/register') !== -1 || url.indexOf('/send') !== -1 || url.indexOf('/forget_pwd') !== -1) {
      xhr.addEventListener('load', function() {
        try {
          var detail = '';
          try {
            var j = JSON.parse(xhr.responseText || '{}');
            detail = (j.code === 0 ? 'OK: ' : '') + (j.msg || xhr.responseText || '');
          } catch (e) {
            detail = (xhr.responseText || '').replace(/<[^>]*>/g, ' ').trim().slice(0, 120);
          }
          if (window.YmvidLoginBridge) {
            window.YmvidLoginBridge.onAuthEvent(url, xhr.status, detail);
          }
        } catch (e) {}
      });
      xhr.addEventListener('error', function() {
        if (window.YmvidLoginBridge) {
          window.YmvidLoginBridge.onAuthEvent(url, 0, 'NetworkError');
        }
      });
      xhr.addEventListener('timeout', function() {
        if (window.YmvidLoginBridge) {
          window.YmvidLoginBridge.onAuthEvent(url, 0, 'Timeout (5s)');
        }
      });
    }
    return origSend.apply(this, arguments);
  };
})();
"""

    private val YMVID_COOKIE_ORIGINS = listOf(
        "https://www.ymvid.com",
        "https://ymvid.com",
        "https://www.ymvid.com/login",
    )

    private val KNOWN_YMVID_COOKIE_NAMES = listOf(
        "X-AUTH-TOKEN",
        "JSESSIONID",
        "browser-code-v1",
        "lang",
        "SESSION",
        "remember-me",
    )

    fun hasYmvidWebViewCookies(): Boolean = runCatching {
        val cm = CookieManager.getInstance()
        YMVID_COOKIE_ORIGINS.any { !cm.getCookie(it).isNullOrBlank() }
    }.getOrDefault(false)

    /**
     * Clears ymvid.com cookies from Android WebView's persistent CookieManager and removes
     * ymvid.com localStorage/WebStorage (which stores browser-code-v1 and re-injects it).
     * Falls back to CookieManager.removeAllCookies only if ymvid cookies still remain.
     */
    fun clearYmvidWebViewData(onComplete: () -> Unit = {}) {
        val cm = CookieManager.getInstance()
        val namesToClear = LinkedHashSet<String>(KNOWN_YMVID_COOKIE_NAMES)
        for (origin in YMVID_COOKIE_ORIGINS) {
            val raw = runCatching { cm.getCookie(origin) }.getOrNull().orEmpty()
            for (name in YmvidParser.parseCookieHeader(raw).keys) {
                namesToClear.add(name)
            }
        }

        val expiryAttrs = listOf(
            "Expires=Thu, 01 Jan 1970 00:00:00 GMT; Max-Age=0; Path=/",
            "Expires=Thu, 01 Jan 1970 00:00:00 GMT; Max-Age=0; Path=/; Secure",
            "Expires=Thu, 01 Jan 1970 00:00:00 GMT; Max-Age=0; Path=/; Domain=www.ymvid.com",
            "Expires=Thu, 01 Jan 1970 00:00:00 GMT; Max-Age=0; Path=/; Domain=www.ymvid.com; Secure",
            "Expires=Thu, 01 Jan 1970 00:00:00 GMT; Max-Age=0; Path=/; Domain=.ymvid.com",
            "Expires=Thu, 01 Jan 1970 00:00:00 GMT; Max-Age=0; Path=/; Domain=.ymvid.com; Secure",
            "Expires=Thu, 01 Jan 1970 00:00:00 GMT; Max-Age=0; Path=/login",
            "Expires=Thu, 01 Jan 1970 00:00:00 GMT; Max-Age=0; Path=/login; Secure",
        )

        for (origin in YMVID_COOKIE_ORIGINS) {
            for (name in namesToClear) {
                for (attr in expiryAttrs) {
                    cm.setCookie(origin, "$name=; $attr")
                }
            }
        }
        cm.flush()

        runCatching {
            val storage = WebStorage.getInstance()
            storage.deleteOrigin("https://www.ymvid.com")
            storage.deleteOrigin("https://ymvid.com")
        }

        // If any stubborn/HttpOnly/subpath cookie still remains for ymvid.com, clear all WebView cookies
        // and invoke onComplete after the async removal finishes.
        if (hasYmvidWebViewCookies()) {
            cm.removeAllCookies {
                cm.flush()
                onComplete()
            }
        } else {
            onComplete()
        }
    }

    fun showLoginWebView(
        context: Context,
        startUrl: String = Settings.LOGIN_URL,
        onCookiesChanged: () -> Unit = {}
    ) {
        // Stop any background playback heartbeat before opening WebView so the
        // login browser session never overlaps with an active background heartbeat.
        YmvidProvider.stopPlayStatusHeartbeat()

        val theme = SettingsTheme
        val mainHandler = Handler(Looper.getMainLooper())
        val targetUrl = startUrl.trim().let {
            if (it.startsWith("http://") || it.startsWith("https://")) it else "https://$it"
        }

        var currentUrl = targetUrl
        var dialogRef: Dialog? = null
        var isDismissed = false

        val statusText = TextView(context).apply {
            id = View.generateViewId()
            text = targetUrl
            textSize = 10f
            setTextColor(theme.TEXT_SECONDARY)
            setSingleLine(true)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        fun updateStatus(url: String) {
            currentUrl = url
            mainHandler.post { statusText.text = url }
        }

        val progressBar = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 3.dp(context))
            progressTintList = android.content.res.ColorStateList.valueOf(Color.parseColor("#22C55E"))
            max = 100
            progress = 10
        }

        val webViewContainer = FrameLayout(context).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
            descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        }

        val cookieText = TextView(context).apply {
            text = "Session: Not logged in yet"
            textSize = 11f
            setTextColor(theme.TEXT_SECONDARY)
            setPadding(16.dp(context), 6.dp(context), 16.dp(context), 6.dp(context))
        }

        fun readCurrentCookies(url: String): String? {
            val cm = CookieManager.getInstance()
            cm.flush()
            return cm.getCookie("https://www.ymvid.com")?.takeIf { it.isNotBlank() }
                ?: cm.getCookie(url)?.takeIf { it.isNotBlank() }
                ?: cm.getCookie(targetUrl)?.takeIf { it.isNotBlank() }
        }

        fun refreshCookieDisplay(url: String) {
            val cookies = readCurrentCookies(url)
            val loggedIn = cookies?.contains("X-AUTH-TOKEN=", ignoreCase = true) == true
            mainHandler.post {
                if (loggedIn) {
                    cookieText.text = "✓ Logged in (X-AUTH-TOKEN detected) — press BACK then Save Cookies"
                    cookieText.setTextColor(Color.parseColor("#10B981"))
                } else if (!cookies.isNullOrBlank()) {
                    cookieText.text = "Session cookies present (sign in to unlock full playback)"
                    cookieText.setTextColor(theme.TEXT_SECONDARY)
                } else {
                    cookieText.text = "Session: Not logged in yet"
                    cookieText.setTextColor(theme.TEXT_SECONDARY)
                }
            }
            Log.d(TAG, "Login WebView cookies for $url (loggedIn=$loggedIn)")
        }

        var activeBrowserCode = ""

        fun saveNormalizedCookies(rawCookies: String) {
            val extractedCode = YmvidParser.extractBrowserCode(rawCookies)
            val stableCode = extractedCode
                ?: activeBrowserCode.takeIf { it.isNotBlank() }
                ?: Settings.getBrowserCode()
                ?: YmvidParser.generateBrowserCode()
            Settings.saveBrowserCode(stableCode)
            Settings.saveUserAgent(LOGIN_USER_AGENT)
            val normalized = YmvidParser.ensureBrowserCodeCookie(rawCookies, stableCode)
            Settings.saveCookies(normalized)
            YmvidProvider.onSessionChanged()
        }

        lateinit var webView: WebView

        fun bootstrapAndLoad(url: String, browserCode: String, seedCookies: String?) {
            activeBrowserCode = browserCode
            Settings.saveBrowserCode(browserCode)
            clearYmvidWebViewData {
                mainHandler.post {
                    if (isDismissed) return@post
                    val cm = CookieManager.getInstance()
                    if (!seedCookies.isNullOrBlank()) {
                        for (part in seedCookies.split(';')) {
                            val trimmed = part.trim()
                            if (trimmed.contains('=')) {
                                cm.setCookie("https://www.ymvid.com", trimmed)
                            }
                        }
                    }
                    cm.setCookie(
                        "https://www.ymvid.com",
                        "${YmvidParser.BROWSER_CODE_COOKIE}=$browserCode; Max-Age=2592000; Path=/"
                    )
                    cm.flush()
                    webView.clearCache(true)
                    webView.clearHistory()
                    // Seed localStorage['browser-code-v1'] on https://www.ymvid.com BEFORE /login loads
                    // so script.js skips deterministic FingerprintJS and uses our chosen browserCode.
                    val bootstrapHtml = YmvidParser.buildWebViewBootstrapHtml(browserCode, url)
                    webView.loadDataWithBaseURL(
                        "https://www.ymvid.com/",
                        bootstrapHtml,
                        "text/html",
                        "UTF-8",
                        null,
                    )
                }
            }
        }

        val saveCookiesBtn = SettingsWidgets.pillBtn(
            context,
            "💾 Save Cookies",
            Color.parseColor("#10B981"),
            Color.parseColor("#0B1120"),
            Color.parseColor("#059669")
        ) {
            val cookies = readCurrentCookies(currentUrl)
            if (!cookies.isNullOrBlank()) {
                saveNormalizedCookies(cookies)
                refreshCookieDisplay(currentUrl)
                onCookiesChanged()
                val msg = if (cookies.contains("X-AUTH-TOKEN=", ignoreCase = true)) {
                    "Account cookies saved!"
                } else {
                    "Cookies saved (note: not signed in yet)"
                }
                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(context, "No cookies to save", Toast.LENGTH_SHORT).show()
            }
        }.apply {
            id = View.generateViewId()
        }

        val clearCookiesBtn = SettingsWidgets.pillBtn(
            context,
            "🗑 New ID & Reload",
            Color.parseColor("#EF4444"),
            theme.BG_CARD,
            Color.parseColor("#DC2626")
        ) {
            Settings.removeSavedCookies()
            YmvidProvider.onSessionChanged()
            val freshCode = YmvidParser.generateBrowserCode()
            bootstrapAndLoad(targetUrl, freshCode, seedCookies = null)
            mainHandler.post {
                cookieText.text = "Fresh browser-code-v1 (${freshCode.take(10)}…) — reloading login"
                cookieText.setTextColor(Color.parseColor("#60A5FA"))
                onCookiesChanged()
                Toast.makeText(context, "Cookies cleared & new browser-code generated", Toast.LENGTH_SHORT).show()
            }
        }.apply {
            id = View.generateViewId()
        }

        val cursorHintText = TextView(context).apply {
            text = "D-pad: move cursor · OK: tap · BACK: buttons"
            textSize = 11f
            setTextColor(theme.TEXT_SECONDARY)
        }

        val cookieControls = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(16.dp(context), 8.dp(context), 16.dp(context), 8.dp(context))
            addView(saveCookiesBtn)
            addView(SettingsWidgets.hSpacer(context, 8))
            addView(clearCookiesBtn)
            addView(SettingsWidgets.hSpacer(context, 12))
            addView(cursorHintText)
        }

        webView = WebView(context).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(Color.WHITE)
            // Focusable in touch mode so tapping login inputs opens the TV on-screen keyboard.
            isFocusable = true
            isFocusableInTouchMode = true

            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                useWideViewPort = true
                loadWithOverviewMode = true
                setSupportZoom(false)
                builtInZoomControls = false
                userAgentString = LOGIN_USER_AGENT
                setSupportMultipleWindows(false)
                javaScriptCanOpenWindowsAutomatically = false
            }

            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)

            addJavascriptInterface(
                object {
                    @JavascriptInterface
                    fun onAuthEvent(endpoint: String, status: Int, detail: String) {
                        Log.d(TAG, "Auth XHR $endpoint -> HTTP $status: $detail")
                        mainHandler.post {
                            if (isDismissed) return@post
                            val cleanDetail = detail.trim().ifEmpty { "HTTP $status" }
                            if (status in 200..299 && cleanDetail.startsWith("OK:")) {
                                cookieText.text = "✓ $endpoint: ${cleanDetail.removePrefix("OK:").trim()}"
                                cookieText.setTextColor(Color.parseColor("#10B981"))
                            } else {
                                cookieText.text = "✗ $endpoint (HTTP $status): $cleanDetail"
                                cookieText.setTextColor(Color.parseColor("#EF4444"))
                            }
                        }
                    }
                },
                "YmvidLoginBridge"
            )

            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView, newProgress: Int) {
                    progressBar.progress = newProgress
                    progressBar.visibility = if (newProgress < 100) View.VISIBLE else View.GONE
                }
            }

            webViewClient = object : WebViewClient() {
                override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
                    updateStatus(url)
                }

                override fun onPageFinished(view: WebView, url: String) {
                    updateStatus(url)
                    refreshCookieDisplay(url)
                    if (url.contains("/login", ignoreCase = true) ||
                        url.contains("/register", ignoreCase = true) ||
                        url.contains("/forget_pwd", ignoreCase = true)
                    ) {
                        view.evaluateJavascript(LOGIN_HELPER_JS, null)
                    }
                }

                override fun onReceivedHttpError(
                    view: WebView,
                    request: WebResourceRequest,
                    errorResponse: WebResourceResponse
                ) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && request.isForMainFrame) {
                        val statusCode = errorResponse.statusCode
                        mainHandler.post {
                            if (isDismissed) return@post
                            cookieText.text = "⚠ Page returned HTTP $statusCode — tap New ID & Reload if throttled"
                            cookieText.setTextColor(Color.parseColor("#F59E0B"))
                        }
                    }
                }

                override fun onReceivedError(
                    view: WebView,
                    request: WebResourceRequest,
                    error: WebResourceError
                ) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && request.isForMainFrame) {
                        val desc = error.description
                        mainHandler.post {
                            if (isDismissed) return@post
                            cookieText.text = "⚠ Load error: $desc"
                            cookieText.setTextColor(Color.parseColor("#EF4444"))
                        }
                    }
                }

                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = false
            }
        }

        // Always start from a clean WebView session for ymvid.com; if saved cookies exist,
        // re-seed only those after clearing so stale/banned cookies never linger.
        val savedCookiesBeforeOpen = Settings.getSavedCookies()

        webViewContainer.addView(webView)

        val rootOverlay = FrameLayout(context).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            background = theme.colorDrawable(theme.BG_DARK)
        }

        lateinit var cursorBtn: TextView
        lateinit var tvCursor: TvTouchCursor

        cursorBtn = SettingsWidgets.pillBtn(
            context,
            "🖱 Cursor: ON",
            Color.parseColor("#22C55E"),
            theme.BG_CARD,
            Color.parseColor("#22C55E")
        ) {
            tvCursor.toggle()
            Toast.makeText(
                context,
                if (tvCursor.isActive) "Cursor ON — D-pad to move, OK to tap, BACK for buttons"
                else "Cursor OFF — D-pad navigates buttons",
                Toast.LENGTH_SHORT
            ).show()
        }.apply {
            id = View.generateViewId()
        }

        val closeBtn = SettingsWidgets.pillBtn(
            context,
            "✕ Close",
            theme.TEXT_SECONDARY,
            theme.BG_CARD,
            Color.parseColor("#2A2D3E")
        ) {
            dialogRef?.dismiss()
        }.apply {
            id = View.generateViewId()
        }

        cursorBtn.nextFocusRightId = closeBtn.id
        cursorBtn.nextFocusDownId = saveCookiesBtn.id
        closeBtn.nextFocusLeftId = cursorBtn.id
        closeBtn.nextFocusDownId = clearCookiesBtn.id
        saveCookiesBtn.nextFocusUpId = cursorBtn.id
        saveCookiesBtn.nextFocusRightId = clearCookiesBtn.id
        clearCookiesBtn.nextFocusUpId = closeBtn.id
        clearCookiesBtn.nextFocusLeftId = saveCookiesBtn.id
        clearCookiesBtn.nextFocusRightId = closeBtn.id

        val titleBar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(16.dp(context), 12.dp(context), 10.dp(context), 12.dp(context))
            background = theme.colorDrawable(theme.BG_CARD)

            addView(SettingsWidgets.accentBar(context, Color.parseColor("#22C55E"), Color.parseColor("#16A34A")))
            addView(TextView(context).apply {
                text = "🔐 Ymvid Account Login"
                textSize = 14f
                setTypeface(null, Typeface.BOLD)
                setTextColor(theme.TEXT_PRIMARY)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            addView(SettingsWidgets.hSpacer(context, 8))
            addView(cursorBtn)
            addView(SettingsWidgets.hSpacer(context, 8))
            addView(closeBtn)
        }

        val rootContent = LinearLayout(context).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            orientation = LinearLayout.VERTICAL
            background = theme.colorDrawable(theme.BG_DARK)
            addView(titleBar)
            addView(progressBar)
            addView(webViewContainer)
            addView(cookieControls)
            addView(cookieText)
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(16.dp(context), 6.dp(context), 16.dp(context), 8.dp(context))
                background = theme.colorDrawable(theme.BG_CARD)
                addView(statusText)
            })
        }

        rootOverlay.addView(rootContent)

        tvCursor = TvTouchCursor(context, rootOverlay, rootContent, webView) { active ->
            cursorBtn.text = if (active) "🖱 Cursor: ON" else "🖱 Cursor: OFF"
            cursorHintText.text = if (active) {
                "D-pad: move cursor · OK: tap · BACK: buttons"
            } else {
                "D-pad: buttons · BACK: close"
            }
            if (active) {
                webViewContainer.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
                webView.isFocusable = true
                webView.isFocusableInTouchMode = true
            } else {
                webView.clearFocus()
                webViewContainer.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
                webView.isFocusable = false
                webView.isFocusableInTouchMode = false
                saveCookiesBtn.post {
                    saveCookiesBtn.isFocusableInTouchMode = true
                    saveCookiesBtn.requestFocus()
                    saveCookiesBtn.isFocusableInTouchMode = false
                }
            }
        }

        dialogRef = object : Dialog(context, android.R.style.Theme_Black_NoTitleBar_Fullscreen) {
            override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                if (event.keyCode == KeyEvent.KEYCODE_BACK && tvCursor.isActive) {
                    if (event.action == KeyEvent.ACTION_UP) {
                        tvCursor.hide()
                    }
                    return true
                }
                if (tvCursor.onKeyEvent(event)) return true
                return super.dispatchKeyEvent(event)
            }

            @Suppress("DEPRECATION")
            @Deprecated("Deprecated in Java")
            override fun onBackPressed() {
                if (tvCursor.isActive) {
                    tvCursor.hide()
                } else {
                    super.onBackPressed()
                }
            }
        }.apply {
            requestWindowFeature(Window.FEATURE_NO_TITLE)
            setContentView(rootOverlay)
            setCancelable(true)
            setOnDismissListener {
                isDismissed = true
                // Auto-save cookies on dismiss if the user successfully logged in
                val cookies = readCurrentCookies(currentUrl)
                if (!cookies.isNullOrBlank() && cookies.contains("X-AUTH-TOKEN=", ignoreCase = true)) {
                    saveNormalizedCookies(cookies)
                }
                tvCursor.destroy()
                webView.stopLoading()
                webView.destroy()
                onCookiesChanged()
            }
            window?.apply {
                clearFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
                setBackgroundDrawable(theme.colorDrawable(theme.BG_DARK))
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    @Suppress("DEPRECATION") setDecorFitsSystemWindows(false)
                    rootContent.setOnApplyWindowInsetsListener { view, insets ->
                        val ime = insets.getInsets(WindowInsets.Type.ime() or WindowInsets.Type.systemBars())
                        view.setPadding(ime.left, ime.top, ime.right, ime.bottom)
                        insets
                    }
                } else {
                    @Suppress("DEPRECATION") setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
                }
            }
            show()
            window?.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
        }

        val initialBrowserCode = if (!savedCookiesBeforeOpen.isNullOrBlank()) {
            YmvidParser.extractBrowserCode(savedCookiesBeforeOpen)
                ?: Settings.getBrowserCode()
                ?: YmvidParser.generateBrowserCode()
        } else {
            // Fresh login after clearing cookies: always rotate to a brand-new browser-code-v1
            // so we never reuse a previously flagged Android TV FingerprintJS hash.
            YmvidParser.generateBrowserCode()
        }

        bootstrapAndLoad(targetUrl, initialBrowserCode, seedCookies = savedCookiesBeforeOpen)

        rootOverlay.post { tvCursor.show() }
    }
}
