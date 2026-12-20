package com.ottblast.kids

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class KidsPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(KidsProvider())
    }
}
