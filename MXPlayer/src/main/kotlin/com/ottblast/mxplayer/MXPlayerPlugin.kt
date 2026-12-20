package com.ottblast.mxplayer

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class MXPlayerPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(MXPlayerProvider())
    }
}
