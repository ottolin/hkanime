package com.ymvid

import com.lagradost.cloudstream3.plugins.BasePlugin
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin

@CloudstreamPlugin
class YmvidPlugin : BasePlugin() {
    override fun load() {
        registerMainAPI(YmvidProvider())
    }
}
