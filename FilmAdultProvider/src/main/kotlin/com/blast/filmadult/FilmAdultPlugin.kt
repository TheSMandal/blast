package com.blast.filmadult

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class FilmAdultPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(FilmAdultProvider())
    }
}
