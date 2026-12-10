package com.ymvid.settings

import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.lagradost.cloudstream3.CloudStreamApp
import com.lagradost.cloudstream3.app
import com.ymvid.YmvidParser
import com.ymvid.YmvidProvider
import com.ymvid.settings.SettingsTheme.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Ymvid Settings dialog for managing account login cookies.
 * Designed for both touch and Android TV D-pad navigation with full-width
 * focusable rows and explicit vertical focus chaining.
 */
internal object SettingsDialog {

    fun show(context: Context, onSave: () -> Unit) {
        val theme   = SettingsTheme
        val pending = mutableMapOf<String, Any?>()

        val scroll = ScrollView(context).apply {
            isScrollbarFadingEnabled = true
            background               = theme.colorDrawable(theme.BG_DARK)
            isFocusable              = false
            descendantFocusability   = ScrollView.FOCUS_AFTER_DESCENDANTS
        }

        val layout = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, 12.dp(context))
            background = theme.colorDrawable(theme.BG_DARK)
        }

        layout.addView(buildHeroBanner(context))
        layout.addView(View(context).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 6.dp(context))
        })

        val (cardView, initialFocusView, bindDialogButtons) = buildAccountCard(context, pending)
        layout.addView(cardView)

        scroll.addView(layout)

        val dialog = AlertDialog.Builder(context, android.R.style.Theme_Material_Dialog)
            .setView(scroll)
            .setPositiveButton("Save") { _, _ ->
                pending.forEach { (key, value) ->
                    when (value) {
                        is Boolean -> CloudStreamApp.setKey(key, value)
                        is Int     -> CloudStreamApp.setKey(key, value)
                        is String  -> CloudStreamApp.setKey(key, value)
                        null       -> CloudStreamApp.setKey(key, null as String?)
                    }
                }
                if (pending.isNotEmpty()) {
                    Settings.bumpSessionVersion()
                    YmvidProvider.onSessionChanged()
                }
                onSave()
            }
            .setNegativeButton("Cancel", null)
            .create()

        dialog.window?.setBackgroundDrawable(theme.roundRect(theme.BG_DARK, 20f.dp(context)))
        dialog.show()
        dialog.window?.setLayout(
            (context.resources.displayMetrics.widthPixels * 0.95).toInt(),
            android.view.WindowManager.LayoutParams.WRAP_CONTENT
        )

        val positiveBtn = dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.apply {
            if (id == View.NO_ID) id = View.generateViewId()
            setTextColor(theme.ACCENT_START)
            isAllCaps = false
            background = theme.stateDrawable(context)
        }
        val negativeBtn = dialog.getButton(AlertDialog.BUTTON_NEGATIVE)?.apply {
            if (id == View.NO_ID) id = View.generateViewId()
            setTextColor(theme.TEXT_SECONDARY)
            isAllCaps = false
            background = theme.stateDrawable(context)
        }

        bindDialogButtons(positiveBtn, negativeBtn)
        initialFocusView.post {
            initialFocusView.requestFocus()
        }
    }

    private fun buildToggleRow(
        context: Context,
        label: String,
        subtitle: String,
        databaseKey: String,
        defaultState: Boolean,
        pending: MutableMap<String, Any?>,
        onChanged: () -> Unit = {}
    ): View {
        val theme   = SettingsTheme
        val checked = pending[databaseKey] as? Boolean
            ?: CloudStreamApp.getKey<Boolean>(databaseKey) ?: defaultState

        val sw = SettingsWidgets.styledSwitch(context, checked)

        return LinearLayout(context).apply {
            id = View.generateViewId()
            orientation = LinearLayout.HORIZONTAL
            setPadding(20.dp(context), 12.dp(context), 16.dp(context), 12.dp(context))
            gravity     = Gravity.CENTER_VERTICAL
            isClickable = true
            isFocusable = true
            isFocusableInTouchMode = false
            background  = theme.stateDrawable(context)

            val textCol = LinearLayout(context).apply {
                orientation  = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            textCol.addView(TextView(context).apply {
                text = label
                textSize = 15f
                setTypeface(null, Typeface.BOLD)
                setTextColor(theme.TEXT_PRIMARY)
            })
            textCol.addView(TextView(context).apply {
                text = subtitle
                textSize = 12f
                setTextColor(theme.TEXT_SECONDARY)
                setPadding(0, 2.dp(context), 0, 0)
            })
            addView(textCol)
            addView(sw)

            setOnClickListener {
                sw.isChecked = !sw.isChecked
                pending[databaseKey] = sw.isChecked
                sw.animate().scaleX(0.92f).scaleY(0.92f).setDuration(80).withEndAction {
                    sw.animate().scaleX(1f).scaleY(1f).setDuration(120).start()
                }.start()
                onChanged()
            }
        }
    }

    private fun buildActionRow(
        context: Context,
        title: String,
        subtitleView: TextView? = null,
        badgeLabel: String,
        badgeTextColor: Int,
        badgeBgColor: Int,
        badgeBorderColor: Int,
        onClick: () -> Unit
    ): LinearLayout {
        val theme = SettingsTheme
        return LinearLayout(context).apply {
            id = View.generateViewId()
            orientation = LinearLayout.HORIZONTAL
            setPadding(20.dp(context), 12.dp(context), 16.dp(context), 12.dp(context))
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            isFocusable = true
            isFocusableInTouchMode = false
            background = theme.stateDrawable(context)

            val textCol = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            textCol.addView(TextView(context).apply {
                text = title
                textSize = 14f
                setTypeface(null, Typeface.BOLD)
                setTextColor(theme.TEXT_PRIMARY)
            })
            if (subtitleView != null) {
                textCol.addView(subtitleView)
            }
            addView(textCol)

            addView(TextView(context).apply {
                text = badgeLabel
                textSize = 11f
                setTypeface(null, Typeface.BOLD)
                setTextColor(badgeTextColor)
                setPadding(12.dp(context), 6.dp(context), 12.dp(context), 6.dp(context))
                background = GradientDrawable().apply {
                    cornerRadius = 99f
                    setColor(badgeBgColor)
                    setStroke(1.dp(context).coerceAtLeast(1), badgeBorderColor)
                }
                isClickable = false
                isFocusable = false
            })

            setOnClickListener { onClick() }
        }
    }

    private fun showManualCookieDialog(context: Context, onSaved: () -> Unit) {
        val theme = SettingsTheme
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(20.dp(context), 16.dp(context), 20.dp(context), 8.dp(context))
            background = theme.colorDrawable(theme.BG_DARK)
        }
        container.addView(TextView(context).apply {
            text = "Paste Cookie header from Chrome (must include X-AUTH-TOKEN, JSESSIONID, and browser-code-v1):"
            textSize = 12f
            setTextColor(theme.TEXT_SECONDARY)
            setPadding(0, 0, 0, 10.dp(context))
        })
        val input = EditText(context).apply {
            setText(Settings.getSavedCookies().orEmpty())
            hint = "browser-code-v1=...; JSESSIONID=...; X-AUTH-TOKEN=..."
            setTextColor(theme.TEXT_PRIMARY)
            setHintTextColor(theme.TEXT_SECONDARY)
            textSize = 12f
            minLines = 3
            maxLines = 6
            setPadding(12.dp(context), 10.dp(context), 12.dp(context), 10.dp(context))
            background = theme.inputBackground(context)
        }
        container.addView(input)

        val dlg = AlertDialog.Builder(context, android.R.style.Theme_Material_Dialog)
            .setTitle("Paste Ymvid Cookies")
            .setView(container)
            .setPositiveButton("Save") { _, _ ->
                val raw = input.text?.toString()?.trim().orEmpty()
                if (raw.isNotEmpty()) {
                    val extractedCode = YmvidParser.extractBrowserCode(raw)
                    val stableCode = extractedCode
                        ?: Settings.getBrowserCode()
                        ?: YmvidParser.generateBrowserCode()
                    Settings.saveBrowserCode(stableCode)
                    Settings.saveUserAgent(Settings.DESKTOP_USER_AGENT)
                    Settings.saveCookies(YmvidParser.ensureBrowserCodeCookie(raw, stableCode))
                    YmvidProvider.onSessionChanged()
                    onSaved()
                    Toast.makeText(context, "Cookies saved!", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(context, "Cookie string is empty", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("Cancel", null)
            .create()
        dlg.window?.setBackgroundDrawable(theme.roundRect(theme.BG_DARK, 16f.dp(context)))
        dlg.show()
    }

    private fun buildAccountCard(
        context: Context,
        pending: MutableMap<String, Any?>
    ): Triple<View, View, (View?, View?) -> Unit> {
        val theme = SettingsTheme
        val card  = SettingsWidgets.cardContainer(context)

        card.addView(LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(20.dp(context), 14.dp(context), 16.dp(context), 10.dp(context))
            gravity     = Gravity.CENTER_VERTICAL

            addView(SettingsWidgets.accentBar(context, Color.parseColor("#22C55E"), Color.parseColor("#16A34A")))
            addView(TextView(context).apply {
                text = "🔐 Ymvid Account Session"
                textSize = 12f
                setTypeface(null, Typeface.BOLD)
                setTextColor(theme.TEXT_SECONDARY)
                letterSpacing = 0.08f
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
        })

        val toggleRow = buildToggleRow(
            context = context,
            label = "Use Account Cookies",
            subtitle = "Send saved ymvid.com login session for full-length playback",
            databaseKey = Settings.ACCOUNT_COOKIES_ENABLED,
            defaultState = true,
            pending = pending
        )
        card.addView(toggleRow)
        card.addView(SettingsWidgets.divider(context))

        val focusableRows = mutableListOf<View>(toggleRow)
        var dialogPositiveBtn: View? = null
        var dialogNegativeBtn: View? = null

        fun rewireFocusChain() {
            val activeRows = focusableRows.filter { it.visibility == View.VISIBLE }
            for (i in activeRows.indices) {
                val row = activeRows[i]
                row.nextFocusUpId = if (i > 0) activeRows[i - 1].id else row.id
                row.nextFocusDownId = when {
                    i < activeRows.lastIndex -> activeRows[i + 1].id
                    dialogPositiveBtn != null -> dialogPositiveBtn!!.id
                    else -> View.NO_ID
                }
            }
            val lastRow = activeRows.lastOrNull()
            if (lastRow != null) {
                dialogPositiveBtn?.nextFocusUpId = lastRow.id
                dialogNegativeBtn?.nextFocusUpId = lastRow.id
            }
        }

        val statusText = TextView(context).apply {
            textSize = 12f
            setPadding(0, 2.dp(context), 0, 0)
        }

        lateinit var verifyRow: LinearLayout
        lateinit var removeRow: LinearLayout

        val verifySubtitle = TextView(context).apply {
            text = "Check with ymvid.com whether your saved session is active"
            textSize = 12f
            setTextColor(theme.TEXT_SECONDARY)
            setPadding(0, 2.dp(context), 0, 0)
        }

        fun refreshStatus() {
            val hasCookie = Settings.hasSavedCookies()
            val hasAuth = Settings.hasAuthToken()
            when {
                hasAuth -> {
                    statusText.text = "Status: ✓ Signed in (X-AUTH-TOKEN saved) — tap to re-login"
                    statusText.setTextColor(Color.parseColor("#10B981"))
                }
                hasCookie -> {
                    statusText.text = "Status: Cookies saved (no X-AUTH-TOKEN) — tap to sign in"
                    statusText.setTextColor(Color.parseColor("#F59E0B"))
                }
                else -> {
                    statusText.text = "Status: Guest (limited to 4 pages) — tap to sign in"
                    statusText.setTextColor(theme.TEXT_SECONDARY)
                }
            }
            val hasWebViewCookies = SettingsWebView.hasYmvidWebViewCookies()
            verifyRow.visibility = if (hasCookie) View.VISIBLE else View.GONE
            removeRow.visibility = if (hasCookie || hasWebViewCookies) View.VISIBLE else View.GONE
            rewireFocusChain()
        }

        val loginRow = buildActionRow(
            context = context,
            title = "Sign In on ymvid.com (Browser)",
            subtitleView = statusText,
            badgeLabel = "🌐 Login",
            badgeTextColor = Color.parseColor("#60A5FA"),
            badgeBgColor = Color.parseColor("#0B1120"),
            badgeBorderColor = Color.parseColor("#1D4ED8")
        ) {
            SettingsWebView.showLoginWebView(context, Settings.LOGIN_URL) {
                refreshStatus()
            }
        }

        val pasteSubtitle = TextView(context).apply {
            text = "Paste Cookie header copied from desktop Chrome"
            textSize = 12f
            setTextColor(theme.TEXT_SECONDARY)
            setPadding(0, 2.dp(context), 0, 0)
        }

        val pasteRow = buildActionRow(
            context = context,
            title = "Paste Cookies Manually",
            subtitleView = pasteSubtitle,
            badgeLabel = "📋 Paste",
            badgeTextColor = Color.parseColor("#A78BFA"),
            badgeBgColor = Color.parseColor("#0B1120"),
            badgeBorderColor = Color.parseColor("#6D28D9")
        ) {
            showManualCookieDialog(context) {
                refreshStatus()
            }
        }

        verifyRow = buildActionRow(
            context = context,
            title = "Verify Login Status",
            subtitleView = verifySubtitle,
            badgeLabel = "✓ Test",
            badgeTextColor = Color.parseColor("#10B981"),
            badgeBgColor = Color.parseColor("#0B1120"),
            badgeBorderColor = Color.parseColor("#059669")
        ) {
            val saved = Settings.getSavedCookies()
            if (saved.isNullOrBlank()) {
                Toast.makeText(context, "No saved cookies to verify", Toast.LENGTH_SHORT).show()
                return@buildActionRow
            }
            verifySubtitle.text = "Checking page 5 access on ymvid.com..."
            verifySubtitle.setTextColor(theme.TEXT_SECONDARY)
            val mainHandler = Handler(Looper.getMainLooper())
            CoroutineScope(Dispatchers.IO).launch {
                val fallbackCode = Settings.getBrowserCode()
                    ?: YmvidParser.generateBrowserCode().also { Settings.saveBrowserCode(it) }
                val (_, cookies) = YmvidParser.resolveSessionCookies(saved) { fallbackCode }
                val testUrl = YmvidParser.buildListingUrl("c1-s0-v0-l0-t0-y0/time_desc", 5)
                val headers = mapOf(
                    "User-Agent" to (Settings.getSavedUserAgent() ?: SettingsWebView.LOGIN_USER_AGENT),
                    "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8",
                    "Accept-Language" to "zh-HK,zh;q=0.9,en;q=0.8",
                    "Referer" to YmvidParser.buildListingUrl("c1-s0-v0-l0-t0-y0/time_desc", 4),
                    "Cookie" to YmvidParser.formatCookieHeader(cookies),
                    "Sec-Fetch-Dest" to "document",
                    "Sec-Fetch-Mode" to "navigate",
                    "Sec-Fetch-Site" to "same-origin",
                    "Upgrade-Insecure-Requests" to "1",
                )
                val result = runCatching {
                    val resp = app.get(
                        testUrl,
                        headers = headers,
                        cacheTime = 0,
                    )
                    YmvidParser.mergeUpdatedSessionCookies(saved, resp.cookies)?.let {
                        Settings.saveCookies(it)
                    }
                    val finalUrl = resp.url
                    val html = resp.text
                    val maintenance = YmvidParser.isMaintenanceOrRateLimited(resp.code, html)
                    val items = if (!maintenance && resp.code in 200..299 &&
                        YmvidParser.isAuthenticatedListingResponse(finalUrl, html)
                    ) {
                        YmvidParser.parseListingPage(html).items
                    } else {
                        emptyList()
                    }
                    listOf(items.isNotEmpty(), items.size, finalUrl, maintenance, resp.code)
                }
                mainHandler.post {
                    result.onSuccess { res ->
                        val loggedIn = res[0] as Boolean
                        val itemCount = res[1] as Int
                        val finalUrl = res[2] as String
                        val maintenance = res[3] as Boolean
                        val statusCode = res[4] as Int
                        if (loggedIn) {
                            verifySubtitle.text = "✓ Verified logged in (page 5 loaded: $itemCount items)"
                            verifySubtitle.setTextColor(Color.parseColor("#10B981"))
                            Toast.makeText(context, "Login verified!", Toast.LENGTH_SHORT).show()
                        } else if (maintenance) {
                            verifySubtitle.text = "⚠ Server returned rate-limit / maintenance (HTTP $statusCode)"
                            verifySubtitle.setTextColor(Color.parseColor("#F59E0B"))
                            Toast.makeText(context, "Rate-limited / maintenance (HTTP $statusCode)", Toast.LENGTH_SHORT).show()
                        } else {
                            val reason = if (finalUrl.contains("/login", ignoreCase = true)) {
                                "redirected to /login"
                            } else {
                                "no items returned"
                            }
                            verifySubtitle.text = "✗ Session not logged in ($reason) — please sign in again"
                            verifySubtitle.setTextColor(Color.parseColor("#EF4444"))
                            Toast.makeText(context, "Session not logged in", Toast.LENGTH_SHORT).show()
                        }
                    }.onFailure { err ->
                        verifySubtitle.text = "Check failed: ${err.message ?: "network error"}"
                        verifySubtitle.setTextColor(Color.parseColor("#F59E0B"))
                    }
                }
            }
        }

        removeRow = buildActionRow(
            context = context,
            title = "Remove Saved Cookies",
            subtitleView = null,
            badgeLabel = "✕ Remove",
            badgeTextColor = Color.parseColor("#EF4444"),
            badgeBgColor = Color.parseColor("#0B1120"),
            badgeBorderColor = Color.parseColor("#DC2626")
        ) {
            Settings.removeSavedCookies()
            YmvidProvider.onSessionChanged()
            SettingsWebView.clearYmvidWebViewData {
                Handler(Looper.getMainLooper()).post {
                    refreshStatus()
                    loginRow.requestFocus()
                    Toast.makeText(context, "Saved & browser cookies removed", Toast.LENGTH_SHORT).show()
                }
            }
        }

        card.addView(loginRow)
        card.addView(pasteRow)
        card.addView(verifyRow)
        card.addView(removeRow)
        focusableRows.add(loginRow)
        focusableRows.add(pasteRow)
        focusableRows.add(verifyRow)
        focusableRows.add(removeRow)

        refreshStatus()

        card.addView(View(context).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 6.dp(context))
        })

        SettingsWidgets.fadeInSlide(card)

        val bindDialogButtons: (View?, View?) -> Unit = { pos, neg ->
            dialogPositiveBtn = pos
            dialogNegativeBtn = neg
            rewireFocusChain()
        }

        return Triple(card, loginRow, bindDialogButtons)
    }

    private fun buildHeroBanner(context: Context): View {
        val theme = SettingsTheme
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24.dp(context), 18.dp(context), 24.dp(context), 14.dp(context))
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(Color.parseColor("#1A1730"), theme.BG_DARK)
            )

            addView(View(context).apply {
                layoutParams = LinearLayout.LayoutParams(40.dp(context), 3.dp(context))
                    .also { it.bottomMargin = 10.dp(context) }
                background = GradientDrawable(
                    GradientDrawable.Orientation.LEFT_RIGHT,
                    intArrayOf(theme.ACCENT_START, theme.ACCENT_END)
                ).apply { cornerRadius = 99f }
            })
            addView(TextView(context).apply {
                text = "Ymvid Settings"
                textSize = 20f
                setTypeface(null, Typeface.BOLD)
                setTextColor(theme.TEXT_PRIMARY)
                letterSpacing = -0.02f
            })
            addView(TextView(context).apply {
                text = "Sign in to ymvid.com for uninterrupted playback"
                textSize = 12f
                setTextColor(theme.TEXT_SECONDARY)
                setPadding(0, 4.dp(context), 0, 0)
            })
        }
    }
}
