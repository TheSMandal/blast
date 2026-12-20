package com.ottblast.trending

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class TrendingPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(TrendingProvider())
    }
}
