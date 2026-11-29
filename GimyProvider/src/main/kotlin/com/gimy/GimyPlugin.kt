package com.gimy

import com.lagradost.cloudstream3.plugins.BasePlugin
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin

@CloudstreamPlugin
class GimyPlugin : BasePlugin() {
    override fun load() {
        registerMainAPI(GimyMoviesProvider())
        registerMainAPI(GimySeriesProvider())
        registerMainAPI(GimyAnimeProvider())
    }
}
