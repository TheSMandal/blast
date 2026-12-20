package com.ottblast.jiohotstar

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class JioHotstarPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(JioHotstarProvider())
    }
}
