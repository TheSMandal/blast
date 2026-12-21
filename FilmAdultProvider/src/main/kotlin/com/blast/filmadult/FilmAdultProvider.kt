package com.blast.filmadult

import com.lagradost.cloudstream3.HomePageList
import com.lagradost.cloudstream3.HomePageResponse
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.SearchResponseList
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.newHomePageResponse
import com.lagradost.cloudstream3.newMovieLoadResponse
import com.lagradost.cloudstream3.newMovieSearchResponse
import com.lagradost.cloudstream3.newSearchResponseList
import com.lagradost.cloudstream3.utils.ExtractorLink
import org.jsoup.nodes.Element
import java.net.URI

/**
 * Reads publicly exposed catalogue metadata only.
 *
 * It deliberately does not defeat login walls, CAPTCHA, DRM, signed-token
 * protections, or hidden/private APIs. Playback is limited to media URLs
 * explicitly exposed in ordinary public HTML video/source elements.
 */
class FilmAdultProvider : MainAPI() {
    override var mainUrl = "https://m.film-adult.com/en"
    override var name = "Film Adult"
    override var lang = "en"
    override val hasMainPage = true
    override val hasChromecastSupport = false
    override val supportedTypes = setOf(TvType.Movie, TvType.Video)

    private data class Card(
        val title: String,
        val url: String,
        val poster: String?,
        val quality: String? = null
    )

    private fun absolute(raw: String?, base: String = mainUrl): String? {
        if (raw.isNullOrBlank()) return null
        return runCatching { URI(base).resolve(raw).toString() }
            .getOrNull()
            ?.takeIf { it.startsWith("https://") || it.startsWith("http://") }
    }

    private fun Element.firstText(vararg selectors: String): String? =
        selectors.firstNotNullOfOrNull { selector ->
            selectFirst(selector)?.text()?.trim()?.takeIf { it.isNotBlank() }
        }

    private fun parseCards(document: org.jsoup.nodes.Document, base: String): List<Card> {
        val seen = linkedSetOf<String>()
        val cards = mutableListOf<Card>()

        // Prefer common catalogue card containers; fall back to semantic article links.
        val candidates = document.select(
            ".movie-item, .film-item, .video-item, .item, .post, article"
        ).ifEmpty { document.select("article a[href]") }

        for (container in candidates) {
            val anchor = if (container.tagName() == "a") container
                else container.selectFirst("a[href]") ?: continue
            val href = absolute(anchor.attr("href"), base) ?: continue
            if (href == base || !seen.add(href)) continue

            val image = container.selectFirst("img")
            val title = anchor.attr("title").ifBlank {
                container.firstText(".title", ".name", "h2", "h3")
                    ?: image?.attr("alt")
                    ?: anchor.text().trim()
            }.trim()
            if (title.length < 2 || title.length > 180) continue

            val poster = absolute(
                image?.let {
                    it.attr("data-src").ifBlank {
                        it.attr("data-lazy-src").ifBlank { it.attr("src") }
                    }
                },
                base
            )
            cards += Card(title, href, poster)
        }
        return cards
    }

    private fun Card.toSearch(): SearchResponse =
        newMovieSearchResponse(title, url, TvType.Movie) {
            posterUrl = poster
        }

    override suspend fun getMainPage(
        page: Int,
        request: MainPageRequest
    ): HomePageResponse {
        val url = if (page <= 1) mainUrl else "$mainUrl/page/$page"
        val document = app.get(url).document
        val cards = parseCards(document, url)
        return newHomePageResponse(
            listOf(HomePageList("Latest", cards.map { it.toSearch() }, true)),
            hasNext = cards.isNotEmpty()
        )
    }

    override suspend fun search(query: String, page: Int): SearchResponseList? {
        val encoded = java.net.URLEncoder.encode(query, "UTF-8")
        // Common public search routes are tried in order; no private API probing.
        val candidates = listOf(
            "$mainUrl/?s=$encoded",
            "$mainUrl/search/$encoded",
            "$mainUrl/search?q=$encoded"
        )
        for (url in candidates) {
            val response = runCatching { app.get(url).document }.getOrNull() ?: continue
            val cards = parseCards(response, url)
            if (cards.isNotEmpty()) return newSearchResponseList(cards.map { it.toSearch() }, false)
        }
        return newSearchResponseList(emptyList(), false)
    }

    override suspend fun load(url: String): LoadResponse? {
        val document = app.get(url).document
        val title = document.selectFirst("h1")?.text()?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: document.title().trim().takeIf { it.isNotBlank() }
            ?: return null
        val poster = absolute(
            document.selectFirst("meta[property=og:image]")?.attr("content")
                ?: document.selectFirst("img")?.let {
                    it.attr("data-src").ifBlank { it.attr("src") }
                },
            url
        )
        val description = document.selectFirst(
            "meta[name=description], meta[property=og:description]"
        )?.attr("content")?.trim()

        return newMovieLoadResponse(title, url, TvType.Movie, url) {
            this.posterUrl = poster
            this.plot = description
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val document = app.get(data).document
        var found = false

        // Only direct media URLs explicitly present in public HTML are accepted.
        val mediaUrls = linkedSetOf<String>()
        document.select("video[src], video source[src], source[src]").forEach { element ->
            absolute(element.attr("src"), data)?.let(mediaUrls::add)
        }

        mediaUrls.forEach { mediaUrl ->
            val link = com.lagradost.cloudstream3.utils.newExtractorLink(
                source = name,
                name = "Public HTML media",
                url = mediaUrl
            ) {
                referer = data
                quality = com.lagradost.cloudstream3.utils.Qualities.Unknown.value
            }
            callback(link)
            found = true
        }
        return found
    }
}
