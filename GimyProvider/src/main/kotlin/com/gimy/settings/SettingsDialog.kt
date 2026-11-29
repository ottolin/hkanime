package com.gimy.settings

import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.lagradost.cloudstream3.CloudStreamApp
import com.gimy.settings.SettingsTheme.dp

/**
 * Assembles the Gimy Settings AlertDialog with Cloudflare settings.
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

        val (cardView, initialFocusView, bindDialogButtons) = buildCloudflareBypassCard(context, pending)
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

    // =========================================================
    //  TOGGLE ROW
    // =========================================================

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
            isClickable = true; isFocusable = true; isFocusableInTouchMode = false
            background  = theme.stateDrawable(context)

            val textCol = LinearLayout(context).apply {
                orientation  = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            textCol.addView(TextView(context).apply {
                text = label; textSize = 15f
                setTypeface(null, Typeface.BOLD); setTextColor(theme.TEXT_PRIMARY)
            })
            textCol.addView(TextView(context).apply {
                text = subtitle; textSize = 12f; setTextColor(theme.TEXT_SECONDARY)
                setPadding(0, 2.dp(context), 0, 0)
            })
            addView(textCol); addView(sw)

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

    // =========================================================
    //  ACTION ROW (full-width D-pad friendly row)
    // =========================================================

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

            // Visual pill badge (non-focusable so the entire row is one clean D-pad target)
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

    // =========================================================
    //  CLOUDFLARE BYPASS CARD
    // =========================================================

    private fun buildCloudflareBypassCard(
        context: Context,
        pending: MutableMap<String, Any?>
    ): Triple<View, View, (View?, View?) -> Unit> {
        val theme = SettingsTheme
        val card  = SettingsWidgets.cardContainer(context)

        // Static non-focusable section header so D-pad goes straight to controls
        card.addView(LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(20.dp(context), 14.dp(context), 16.dp(context), 10.dp(context))
            gravity     = Gravity.CENTER_VERTICAL

            addView(SettingsWidgets.accentBar(context, Color.parseColor("#22C55E"), Color.parseColor("#16A34A")))
            addView(TextView(context).apply {
                text = "🌐 Cloudflare Bypass"
                textSize = 12f
                setTypeface(null, Typeface.BOLD)
                setTextColor(theme.TEXT_SECONDARY)
                letterSpacing = 0.08f
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
        })

        val toggleRow = buildToggleRow(
            context = context,
            label = "Enable Cloudflare Bypass",
            subtitle = "Use saved Cloudflare cookies for requests",
            databaseKey = Settings.CF_BYPASS_ENABLED,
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

        val sites = Settings.getCloudflareBypassDomains()
        sites.forEach { domainObj ->
            val statusText = TextView(context).apply {
                textSize = 12f
                setPadding(0, 2.dp(context), 0, 0)
            }

            lateinit var removeRow: LinearLayout

            fun refreshRow() {
                val hasCookie = Settings.hasSavedCookieForDomain(domainObj.domain)
                statusText.text = if (hasCookie) "Cookie: ✓ Saved — tap to re-verify" else "Cookie: Not Saved — tap to open browser"
                statusText.setTextColor(if (hasCookie) Color.parseColor("#10B981") else theme.TEXT_SECONDARY)
                removeRow.visibility = if (hasCookie) View.VISIBLE else View.GONE
                rewireFocusChain()
            }

            val openRow = buildActionRow(
                context = context,
                title = domainObj.displayName,
                subtitleView = statusText,
                badgeLabel = "🌐 Open",
                badgeTextColor = Color.parseColor("#60A5FA"),
                badgeBgColor = Color.parseColor("#0B1120"),
                badgeBorderColor = Color.parseColor("#1D4ED8")
            ) {
                SettingsWebView.showCloudflareBypass(context, "https://${domainObj.domain}") {
                    refreshRow()
                }
            }

            removeRow = buildActionRow(
                context = context,
                title = "Remove Saved Cookie (${domainObj.displayName})",
                subtitleView = null,
                badgeLabel = "✕ Remove",
                badgeTextColor = Color.parseColor("#EF4444"),
                badgeBgColor = Color.parseColor("#0B1120"),
                badgeBorderColor = Color.parseColor("#DC2626")
            ) {
                Settings.removeCookieForDomain(domainObj.domain)
                refreshRow()
                openRow.requestFocus()
                Toast.makeText(context, "Cookie removed for ${domainObj.displayName}", Toast.LENGTH_SHORT).show()
            }

            card.addView(openRow)
            card.addView(removeRow)
            focusableRows.add(openRow)
            focusableRows.add(removeRow)

            refreshRow()
        }

        card.addView(View(context).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 6.dp(context))
        })

        SettingsWidgets.fadeInSlide(card)

        val bindDialogButtons: (View?, View?) -> Unit = { pos, neg ->
            dialogPositiveBtn = pos
            dialogNegativeBtn = neg
            rewireFocusChain()
        }

        // Start focus on the first site's Open row (or toggleRow if empty)
        val initialFocus = focusableRows.getOrElse(1) { toggleRow }
        return Triple(card, initialFocus, bindDialogButtons)
    }

    // =========================================================
    //  HERO BANNER
    // =========================================================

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
                text = "Gimy Settings"; textSize = 20f
                setTypeface(null, Typeface.BOLD)
                setTextColor(theme.TEXT_PRIMARY); letterSpacing = -0.02f
            })
            addView(TextView(context).apply {
                text = "Configure Cloudflare bypass & cookies"
                textSize = 12f; setTextColor(theme.TEXT_SECONDARY); setPadding(0, 4.dp(context), 0, 0)
            })
        }
    }
}
