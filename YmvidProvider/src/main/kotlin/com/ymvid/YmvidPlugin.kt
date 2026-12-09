package com.ymvid

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin
import com.ymvid.settings.Settings

@CloudstreamPlugin
class YmvidPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(YmvidProvider())

        openSettings = { ctx ->
            Settings.showSettingsDialog(ctx) {}
        }
    }
}
