package com.blast.zee5

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class Zee5Plugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(Zee5Provider())
    }
}
