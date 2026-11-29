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
 * Data access goes through Settings; theme tokens come from SettingsTheme;
 * reusable widgets come from SettingsWidgets.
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
            setPadding(0, 0, 0, 24.dp(context))
            background = theme.colorDrawable(theme.BG_DARK)
        }

        layout.addView(buildHeroBanner(context))
        layout.addView(View(context).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 8.dp(context))
        })

        layout.addView(buildCloudflareBypassCard(context, pending))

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
        dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            ?.apply { setTextColor(theme.ACCENT_START); isAllCaps = false }
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE)
            ?.apply { setTextColor(theme.TEXT_SECONDARY); isAllCaps = false }
    }

    // =========================================================
    //  COLLAPSIBLE CARD TEMPLATE
    // =========================================================

    fun buildCollapsibleCard(
        context: Context,
        title: String,
        startExpanded: Boolean = false,
        accentA: Int = SettingsTheme.ACCENT_START,
        accentB: Int = SettingsTheme.ACCENT_END,
        block: LinearLayout.() -> Unit
    ): View {
        val theme = SettingsTheme
        val card  = SettingsWidgets.cardContainer(context)

        var expanded = startExpanded
        val content  = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, 8.dp(context))
            visibility  = if (expanded) View.VISIBLE else View.GONE
        }
        content.block()

        val chevron = TextView(context).apply {
            text = if (expanded) "▲" else "▼"; textSize = 11f; setTextColor(theme.TEXT_SECONDARY)
        }

        card.addView(LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(20.dp(context), 16.dp(context), 16.dp(context), 16.dp(context))
            gravity     = Gravity.CENTER_VERTICAL
            isClickable = true; isFocusable = true; isFocusableInTouchMode = false
            background  = theme.stateDrawable(context)

            addView(SettingsWidgets.accentBar(context, accentA, accentB))
            addView(TextView(context).apply {
                text = title; textSize = 12f
                setTypeface(null, Typeface.BOLD)
                setTextColor(theme.TEXT_SECONDARY); letterSpacing = 0.08f
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            addView(chevron)

            setOnClickListener {
                expanded = !expanded; chevron.text = if (expanded) "▲" else "▼"
                SettingsWidgets.animateExpand(content, expanded)
            }
        })

        card.addView(content)
        SettingsWidgets.fadeInSlide(card)
        return card
    }

    // =========================================================
    //  TOGGLE ROW
    // =========================================================

    fun buildToggleRow(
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
            orientation = LinearLayout.HORIZONTAL
            setPadding(20.dp(context), 14.dp(context), 16.dp(context), 14.dp(context))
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
                setPadding(0, 3.dp(context), 0, 0)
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
    //  CLOUDFLARE BYPASS CARD
    // =========================================================

    private fun buildCloudflareBypassCard(
        context: Context,
        pending: MutableMap<String, Any?>
    ): View {
        val theme = SettingsTheme
        return buildCollapsibleCard(
            context,
            "🌐 Cloudflare Bypass",
            startExpanded = true,
            accentA = Color.parseColor("#22C55E"),
            accentB = Color.parseColor("#16A34A")
        ) {
            addView(
                buildToggleRow(
                    context = context,
                    label = "Enable Cloudflare Bypass",
                    subtitle = "Use saved Cloudflare cookies for requests",
                    databaseKey = Settings.CF_BYPASS_ENABLED,
                    defaultState = true,
                    pending = pending
                )
            )
            addView(SettingsWidgets.divider(context))

            val sites = Settings.getCloudflareBypassDomains()
            val sitesContainer = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(20.dp(context), 12.dp(context), 16.dp(context), 4.dp(context))
            }

            sitesContainer.addView(TextView(context).apply {
                text = "Tap a site to open the browser and solve Cloudflare challenge:"
                textSize = 12f
                setTextColor(theme.TEXT_SECONDARY)
                setPadding(0, 0, 0, 12.dp(context))
            })

            // Site buttons with save/remove options
            sites.forEach { domainObj ->
                lateinit var statusText: TextView
                lateinit var actionsRow: LinearLayout

                fun refreshRow() {
                    val hasCookie = Settings.hasSavedCookieForDomain(domainObj.domain)
                    statusText.text = if (hasCookie) "✓ Saved" else "Not Saved"
                    statusText.setTextColor(if (hasCookie) Color.parseColor("#10B981") else Color.parseColor("#6B7280"))

                    actionsRow.removeAllViews()
                    actionsRow.addView(
                        SettingsWidgets.pillBtn(
                            context,
                            "🌐 Open",
                            Color.parseColor("#60A5FA"),
                            Color.parseColor("#0B1120"),
                            Color.parseColor("#1D4ED8")
                        ) {
                            SettingsWebView.showCloudflareBypass(context, "https://${domainObj.domain}") { refreshRow() }
                        }
                    )
                    if (hasCookie) {
                        actionsRow.addView(SettingsWidgets.hSpacer(context, 6))
                        actionsRow.addView(
                            SettingsWidgets.pillBtn(
                                context,
                                "✕ Remove",
                                Color.parseColor("#EF4444"),
                                Color.parseColor("#0B1120"),
                                Color.parseColor("#DC2626")
                            ) {
                                Settings.removeCookieForDomain(domainObj.domain)
                                refreshRow()
                                Toast.makeText(context, "Cookie removed for ${domainObj.displayName}", Toast.LENGTH_SHORT).show()
                            }
                        )
                    }
                }

                sitesContainer.addView(LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(0, 4.dp(context), 0, 12.dp(context))

                    // Name and status
                    addView(LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                        addView(TextView(context).apply {
                            text = "${domainObj.displayName} · "
                            textSize = 13f; setTypeface(null, Typeface.BOLD); setTextColor(theme.TEXT_PRIMARY)
                        })
                        statusText = TextView(context).apply { textSize = 12f }
                        addView(statusText)
                    })

                    // Action buttons
                    actionsRow = LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.BOTTOM
                        setPadding(0, 6.dp(context), 0, 0)
                    }
                    addView(actionsRow)

                    refreshRow()
                })
            }

            addView(sitesContainer)
        }
    }

    // =========================================================
    //  HERO BANNER
    // =========================================================

    private fun buildHeroBanner(context: Context): View {
        val theme = SettingsTheme
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(28.dp(context), 32.dp(context), 28.dp(context), 24.dp(context))
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(Color.parseColor("#1A1730"), theme.BG_DARK)
            )

            addView(View(context).apply {
                layoutParams = LinearLayout.LayoutParams(48.dp(context), 4.dp(context))
                    .also { it.bottomMargin = 16.dp(context) }
                background = GradientDrawable(
                    GradientDrawable.Orientation.LEFT_RIGHT,
                    intArrayOf(theme.ACCENT_START, theme.ACCENT_END)
                ).apply { cornerRadius = 99f }
            })
            addView(TextView(context).apply {
                text = "Gimy Settings"; textSize = 22f
                setTypeface(null, Typeface.BOLD)
                setTextColor(theme.TEXT_PRIMARY); letterSpacing = -0.02f
            })
            addView(TextView(context).apply {
                text = "Configure Cloudflare bypass & cookies"
                textSize = 13f; setTextColor(theme.TEXT_SECONDARY); setPadding(0, 6.dp(context), 0, 0)
            })
        }
    }
}
