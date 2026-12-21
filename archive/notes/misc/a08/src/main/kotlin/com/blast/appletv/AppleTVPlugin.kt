package com.blast.appletv

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class AppleTVPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(AppleTVProvider())
    }
}
