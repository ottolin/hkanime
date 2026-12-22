package com.mvffm

import com.lagradost.cloudstream3.plugins.BasePlugin
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin

@CloudstreamPlugin
class MvffmPlugin : BasePlugin() {
    override fun load() {
        registerMainAPI(MvffmMoviesProvider())
        registerMainAPI(MvffmSeriesProvider())
        registerMainAPI(MvffmAnimeProvider())
    }
}
