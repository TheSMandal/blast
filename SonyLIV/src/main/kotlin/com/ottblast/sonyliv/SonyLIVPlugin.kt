package com.ottblast.sonyliv

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class SonyLIVPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(SonyLIVProvider())
    }
}
