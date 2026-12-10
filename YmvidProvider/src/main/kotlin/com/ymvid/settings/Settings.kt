package com.ymvid.settings

import android.content.Context
import com.lagradost.cloudstream3.CloudStreamApp.Companion.getKey
import com.lagradost.cloudstream3.CloudStreamApp.Companion.setKey

object Settings {

    const val ACCOUNT_COOKIES_ENABLED = "ymvid_account_cookies_enabled"
    private const val SAVED_COOKIE_KEY = "ymvid_saved_cookie_ymvid.com"
    private const val BROWSER_CODE_KEY = "ymvid_browser_code_v1"
    private const val SAVED_USER_AGENT_KEY = "ymvid_saved_user_agent"
    const val LOGIN_URL = "https://www.ymvid.com/login"
    const val DESKTOP_USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"

    @Volatile
    var sessionVersion: Long = 0L
        private set

    fun accountCookiesEnabled(): Boolean = getKey<Boolean>(ACCOUNT_COOKIES_ENABLED) ?: true

    fun saveCookies(cookies: String) {
        setKey(SAVED_COOKIE_KEY, cookies.trim())
        sessionVersion++
    }

    fun getSavedCookies(): String? =
        getKey<String>(SAVED_COOKIE_KEY)?.takeIf { it.isNotBlank() }

    fun getBrowserCode(): String? =
        getKey<String>(BROWSER_CODE_KEY)?.takeIf { it.isNotBlank() }

    fun saveBrowserCode(code: String) {
        val trimmed = code.trim()
        if (trimmed.isNotEmpty()) {
            setKey(BROWSER_CODE_KEY, trimmed)
        }
    }

    fun getSavedUserAgent(): String? =
        getKey<String>(SAVED_USER_AGENT_KEY)?.takeIf { it.isNotBlank() }

    fun saveUserAgent(userAgent: String) {
        val trimmed = userAgent.trim()
        if (trimmed.isNotEmpty()) {
            setKey(SAVED_USER_AGENT_KEY, trimmed)
        }
    }

    fun hasSavedCookies(): Boolean = !getSavedCookies().isNullOrBlank()

    fun hasAuthToken(): Boolean =
        getSavedCookies()?.contains("X-AUTH-TOKEN=", ignoreCase = true) == true

    fun removeSavedCookies() {
        setKey(SAVED_COOKIE_KEY, null as String?)
        setKey(BROWSER_CODE_KEY, null as String?)
        setKey(SAVED_USER_AGENT_KEY, null as String?)
        sessionVersion++
    }

    fun bumpSessionVersion() {
        sessionVersion++
    }

    fun showSettingsDialog(context: Context, onSave: () -> Unit) =
        SettingsDialog.show(context, onSave)
}
