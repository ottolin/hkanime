package com.gimy.settings

import android.content.Context
import android.net.Uri
import com.lagradost.cloudstream3.CloudStreamApp.Companion.getKey
import com.lagradost.cloudstream3.CloudStreamApp.Companion.setKey

object Settings {

    // ── Cloudflare keys ──────────────────────────────────────
    const val CF_BYPASS_ENABLED = "gimy_cloudflare_webview_bypass_enabled"
    private const val CF_COOKIE_KEY_PREFIX = "gimy_cf_cookie_"

    // ── Cloudflare configuration ─────────────────────────────
    fun cloudflareBypassEnabled(): Boolean = getKey<Boolean>(CF_BYPASS_ENABLED) ?: true

    private fun normalizeBypassDomain(domain: String): String {
        return domain.trim()
            .removePrefix("https://")
            .removePrefix("http://")
            .removePrefix("www.")
            .substringBefore('/')
            .lowercase()
            .trim()
    }

    data class BypassDomain(val domain: String, val displayName: String)

    private val CLOUDFLARE_BYPASS_SITES = listOf(
        BypassDomain("gimyai.tw/find/-------------.html?wd=hi", "Gimy 劇迷"),
    )

    fun getCloudflareBypassDomains(): List<BypassDomain> = CLOUDFLARE_BYPASS_SITES

    fun hasCloudflareBypassForUrl(url: String): Boolean {
        val host = Uri.parse(url).host?.lowercase()?.trim().orEmpty()
        if (host.isBlank()) return false
        return CLOUDFLARE_BYPASS_SITES.any { site ->
            val normalizedDomain = normalizeBypassDomain(site.domain)
            normalizedDomain.isNotBlank() && (host == normalizedDomain || host.endsWith(".$normalizedDomain"))
        }
    }

    // ── Per-domain cookie persistence (Cloudflare bypass) ────
    private fun cookieKeyForDomain(urlOrDomain: String): String {
        val domain = if (urlOrDomain.contains("://")) {
            Uri.parse(urlOrDomain).host?.lowercase()?.removePrefix("www.")
                ?: normalizeBypassDomain(urlOrDomain)
        } else {
            normalizeBypassDomain(urlOrDomain)
        }
        return "$CF_COOKIE_KEY_PREFIX$domain"
    }

    fun saveCookieForDomain(urlOrDomain: String, cookies: String) {
        setKey(cookieKeyForDomain(urlOrDomain), cookies.trim())
    }

    fun getCookieForDomain(urlOrDomain: String): String? =
        getKey<String>(cookieKeyForDomain(urlOrDomain))?.takeIf { it.isNotBlank() }

    fun hasSavedCookieForDomain(urlOrDomain: String): Boolean =
        !getCookieForDomain(urlOrDomain).isNullOrBlank()

    fun removeCookieForDomain(urlOrDomain: String) {
        setKey(cookieKeyForDomain(urlOrDomain), null as String?)
    }

    // ── Entry point ──────────────────────────────────────────
    fun showSettingsDialog(context: Context, onSave: () -> Unit) =
        SettingsDialog.show(context, onSave)
}
