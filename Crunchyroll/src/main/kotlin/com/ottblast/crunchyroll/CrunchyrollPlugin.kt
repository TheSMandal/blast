package com.ottblast.crunchyroll

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class CrunchyrollPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(CrunchyrollProvider())
    }
}
