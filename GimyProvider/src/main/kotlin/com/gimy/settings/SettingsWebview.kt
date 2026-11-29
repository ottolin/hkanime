package com.gimy.settings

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
import android.view.View
import android.view.Window
import android.view.WindowInsets
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import com.gimy.settings.SettingsTheme.dp

// WebView dialog for solving Cloudflare challenges and saving cookies.
@SuppressLint("SetJavaScriptEnabled")
internal object SettingsWebView {

    private const val TAG = "GimyCloudflare"

    // CF_BYPASS_USER_AGENT for cookie validation
    internal const val CF_BYPASS_USER_AGENT =
        "Mozilla/5.0 (Linux; Android 12; Pixel 6) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.6367.82 Mobile Safari/537.36"
    private const val SPOOF_JS =
        "if(!window.__csxSpoofed){window.__csxSpoofed=!0;let ua='Mozilla/5.0 (Linux; Android 12; Pixel 6) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.6367.82 Mobile Safari/537.36';try{Object.defineProperty(navigator,'userAgent',{get:()=>ua});Object.defineProperty(navigator,'appVersion',{get:()=>ua.replace('Mozilla/','')})}catch(e){}if(!window.chrome)window.chrome={runtime:{},loadTimes:()=>{},csi:()=>{}}}"

    fun showCloudflareBypass(context: Context, startUrl: String, onCookiesChanged: () -> Unit = {}) {
        val theme = SettingsTheme
        val mainHandler = Handler(Looper.getMainLooper())
        val targetUrl = startUrl.trim().let {
            if (it.startsWith("http://") || it.startsWith("https://")) it else "https://$it"
        }

        var currentUrl = targetUrl
        var dialogRef: Dialog? = null

        val statusText = TextView(context).apply {
            id = View.generateViewId()
            text = targetUrl; textSize = 10f; setTextColor(theme.TEXT_SECONDARY); setSingleLine(true)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        fun updateStatus(url: String) {
            currentUrl = url
            mainHandler.post { statusText.text = url }
        }

        val progressBar = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 3.dp(context))
            progressTintList = android.content.res.ColorStateList.valueOf(Color.parseColor("#22C55E"))
            max = 100; progress = 10
        }

        val webViewContainer = FrameLayout(context).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
        }

        val cookieText = TextView(context).apply {
            text = "Cookies: <none>"
            textSize = 11f; setTextColor(theme.TEXT_SECONDARY)
            setPadding(16.dp(context), 6.dp(context), 16.dp(context), 6.dp(context))
        }

        fun refreshCookieDisplay(url: String) {
            val cookies = CookieManager.getInstance().getCookie(url)?.takeIf { it.isNotBlank() } ?: "<none>"
            mainHandler.post {
                cookieText.text = "Cookies: $cookies"
            }
            Log.d(TAG, "Cloudflare bypass cookies for $url: $cookies")
        }

        val cookieControls = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(16.dp(context), 6.dp(context), 16.dp(context), 6.dp(context))
            addView(
                SettingsWidgets.pillBtn(
                    context,
                    "💾 Save Cookies",
                    Color.parseColor("#10B981"),
                    Color.parseColor("#0B1120"),
                    Color.parseColor("#059669")
                ) {
                    val cookies = CookieManager.getInstance().getCookie(currentUrl)
                    if (!cookies.isNullOrBlank()) {
                        Settings.saveCookieForDomain(currentUrl, cookies)
                        Log.d(TAG, "Saved cookies for $currentUrl: ${cookies.take(50)}...")
                        refreshCookieDisplay(currentUrl)
                        onCookiesChanged()
                        Toast.makeText(context, "Cookies saved!", Toast.LENGTH_SHORT).show()
                    } else {
                        Toast.makeText(context, "No cookies to save", Toast.LENGTH_SHORT).show()
                    }
                }
            )
        }

        val webView = WebView(context).apply {
            layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
            setBackgroundColor(Color.WHITE)
            isFocusable = true; isFocusableInTouchMode = true

            settings.apply {
                javaScriptEnabled = true; domStorageEnabled = true
                mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                useWideViewPort = true; loadWithOverviewMode = true
                setSupportZoom(false); builtInZoomControls = false
                userAgentString = CF_BYPASS_USER_AGENT
                setSupportMultipleWindows(true)
                javaScriptCanOpenWindowsAutomatically = true
            }

            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)

            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView, newProgress: Int) {
                    progressBar.progress = newProgress
                    progressBar.visibility = if (newProgress < 100) View.VISIBLE else View.GONE
                }
            }

            webViewClient = object : WebViewClient() {
                override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
                    updateStatus(url)
                    // Load saved cookies for this domain
                    val savedCookie = Settings.getCookieForDomain(url)
                    if (!savedCookie.isNullOrBlank()) {
                        CookieManager.getInstance().setCookie(url, savedCookie)
                        Log.d(TAG, "Loaded saved cookies for $url: ${savedCookie.take(50)}...")
                        Toast.makeText(context, "Loaded saved cookies", Toast.LENGTH_SHORT).show()
                    }
                    Log.d(TAG, "Cloudflare bypass WebView started: $url")
                }

                override fun onPageFinished(view: WebView, url: String) {
                    updateStatus(url)
                    view.evaluateJavascript(SPOOF_JS, null)
                    refreshCookieDisplay(url)
                    Log.d(TAG, "Cloudflare bypass WebView finished: $url")
                }

                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = false
            }
        }

        webViewContainer.addView(webView)

        // ── TV D-pad touch cursor ─────────────────────────────
        // Lets Android TV users (D-pad only, no touchscreen) tap through
        // touch-only elements such as Cloudflare CAPTCHA checkboxes.
        val tvCursor = TvTouchCursor(context, webViewContainer, webView)

        val titleBar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(16.dp(context), 12.dp(context), 10.dp(context), 12.dp(context))
            background = theme.colorDrawable(theme.BG_CARD)

            addView(SettingsWidgets.accentBar(context, Color.parseColor("#22C55E"), Color.parseColor("#16A34A")))
            addView(TextView(context).apply {
                text = "🌐 Cloudflare Bypass"; textSize = 14f; setTypeface(null, Typeface.BOLD)
                setTextColor(theme.TEXT_PRIMARY)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            addView(SettingsWidgets.hSpacer(context, 8))
            addView(SettingsWidgets.pillBtn(context, "🖱 TV Cursor", Color.parseColor("#22C55E"), theme.BG_CARD, Color.parseColor("#22C55E")) {
                tvCursor.toggle()
                Toast.makeText(
                    context,
                    if (tvCursor.isActive) "Touch cursor ON — D-pad to move, OK to tap" else "Touch cursor OFF",
                    Toast.LENGTH_SHORT
                ).show()
            })
            addView(SettingsWidgets.hSpacer(context, 8))
            addView(SettingsWidgets.pillBtn(context, "✕ Close", theme.TEXT_SECONDARY, theme.BG_CARD, Color.parseColor("#2A2D3E")) { dialogRef?.dismiss() })
        }

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL; background = theme.colorDrawable(theme.BG_DARK)
            addView(titleBar); addView(progressBar); addView(webViewContainer)
            addView(cookieControls)
            addView(cookieText)
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(16.dp(context), 6.dp(context), 16.dp(context), 8.dp(context))
                background = theme.colorDrawable(theme.BG_CARD)
                addView(statusText)
            })
        }

        dialogRef = object : Dialog(context, android.R.style.Theme_Black_NoTitleBar_Fullscreen) {
            override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
                // BACK first turns the cursor off (if on) instead of closing the dialog.
                if (event.keyCode == android.view.KeyEvent.KEYCODE_BACK
                    && event.action == android.view.KeyEvent.ACTION_UP
                    && tvCursor.isActive
                ) {
                    tvCursor.hide()
                    return true
                }
                if (tvCursor.onKeyEvent(event)) return true
                return super.dispatchKeyEvent(event)
            }
        }.apply {
            requestWindowFeature(Window.FEATURE_NO_TITLE); setContentView(root); setCancelable(true)
            setOnDismissListener {
                tvCursor.destroy()
                webView.stopLoading(); webView.destroy()
                onCookiesChanged()
            }
            window?.apply {
                setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
                clearFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
                setBackgroundDrawable(theme.colorDrawable(theme.BG_DARK))
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    @Suppress("DEPRECATION") setDecorFitsSystemWindows(false)
                    root.setOnApplyWindowInsetsListener { view, insets ->
                        val ime = insets.getInsets(WindowInsets.Type.ime() or WindowInsets.Type.systemBars())
                        view.setPadding(ime.left, ime.top, ime.right, ime.bottom)
                        insets
                    }
                } else {
                    @Suppress("DEPRECATION") setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
                }
            }
            show()
        }

        webView.clearCache(true)
        webView.clearHistory()
        webView.loadUrl(targetUrl)
        webView.requestFocus()
    }
}
