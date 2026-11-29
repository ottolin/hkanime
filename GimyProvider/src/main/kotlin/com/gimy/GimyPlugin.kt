package com.gimy

import android.content.Context
import com.gimy.settings.Settings
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class GimyPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(GimyMoviesProvider())
        registerMainAPI(GimySeriesProvider())
        registerMainAPI(GimyAnimeProvider())

        openSettings = { ctx ->
            Settings.showSettingsDialog(ctx) {}
        }
    }
}
