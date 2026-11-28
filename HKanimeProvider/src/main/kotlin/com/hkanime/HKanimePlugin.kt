package com.hkanime

import com.lagradost.cloudstream3.plugins.BasePlugin
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin

@CloudstreamPlugin
class HKanimePlugin : BasePlugin() {
    override fun load() {
        registerMainAPI(HKanimeProvider())
    }
}
