package com.ymvid.settings

import android.content.Context
import com.lagradost.cloudstream3.CloudStreamApp.Companion.getKey
import com.lagradost.cloudstream3.CloudStreamApp.Companion.setKey

object Settings {

    const val ACCOUNT_COOKIES_ENABLED = "ymvid_account_cookies_enabled"
    private const val SAVED_COOKIE_KEY = "ymvid_saved_cookie_ymvid.com"
    const val LOGIN_URL = "https://www.ymvid.com/login"

    fun accountCookiesEnabled(): Boolean = getKey<Boolean>(ACCOUNT_COOKIES_ENABLED) ?: true

    fun saveCookies(cookies: String) {
        setKey(SAVED_COOKIE_KEY, cookies.trim())
    }

    fun getSavedCookies(): String? =
        getKey<String>(SAVED_COOKIE_KEY)?.takeIf { it.isNotBlank() }

    fun hasSavedCookies(): Boolean = !getSavedCookies().isNullOrBlank()

    fun hasAuthToken(): Boolean =
        getSavedCookies()?.contains("X-AUTH-TOKEN=", ignoreCase = true) == true

    fun removeSavedCookies() {
        setKey(SAVED_COOKIE_KEY, null as String?)
    }

    fun showSettingsDialog(context: Context, onSave: () -> Unit) =
        SettingsDialog.show(context, onSave)
}
