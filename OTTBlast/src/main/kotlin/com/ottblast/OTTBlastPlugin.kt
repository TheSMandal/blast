package com.ottblast

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class OTTBlastPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(OTTBlastProvider())
    }
}
