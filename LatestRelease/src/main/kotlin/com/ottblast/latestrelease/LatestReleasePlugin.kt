package com.ottblast.latestrelease

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class LatestReleasePlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(LatestReleaseProvider())
    }
}
