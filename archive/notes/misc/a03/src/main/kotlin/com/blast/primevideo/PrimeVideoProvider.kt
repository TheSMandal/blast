package com.blast.primevideo

import com.fasterxml.jackson.annotation.JsonProperty
import com.lagradost.cloudstream3.Actor
import com.lagradost.cloudstream3.ActorData
import com.lagradost.cloudstream3.Episode
import com.lagradost.cloudstream3.HomePageList
import com.lagradost.cloudstream3.HomePageResponse
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.Score
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.SearchResponseList
import com.lagradost.cloudstream3.SeasonData
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.USER_AGENT
import com.lagradost.cloudstream3.addDate
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.mainPageOf
import com.lagradost.cloudstream3.newEpisode
import com.lagradost.cloudstream3.newHomePageResponse
import com.lagradost.cloudstream3.newMovieLoadResponse
import com.lagradost.cloudstream3.newMovieSearchResponse
import com.lagradost.cloudstream3.newSearchResponseList
import com.lagradost.cloudstream3.newSubtitleFile
import com.lagradost.cloudstream3.newTvSeriesLoadResponse
import com.lagradost.cloudstream3.newTvSeriesSearchResponse
import com.lagradost.cloudstream3.network.WebViewResolver
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.newExtractorLink
import java.net.URLEncoder
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull

class PrimeVideoProvider : MainAPI() {
    override var mainUrl = "https://net78.cc"
    override var name = "Prime Video"
    override var lang = "hi"
    override val hasMainPage = true
    override val hasQuickSearch = true
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries)

    companion object {
        private val STREAM_URL_REGEX = Regex(
            """\.(m3u8|mpd|mp4|mkv|webm)(\?|$)|videoplayback|/manifest|playlist|/range/""",
            RegexOption.IGNORE_CASE
        )

        // Clicks the player's own play control (and retries), mutes the
        // video, and never touches links/ads. Idempotent: the resolver
        // re-runs the script on intercepted requests.
        private const val PLAY_CLICK_SCRIPT = """
            (function() {
              if (window.__blastPlayClick) return;
              window.__blastPlayClick = true;
              var tries = 0;
              var timer = setInterval(function() {
                tries++;
                if (tries > 40) { clearInterval(timer); return; }
                try {
                  var videos = document.querySelectorAll('video');
                  videos.forEach(function(v) {
                    v.muted = true;
                    if (v.paused) { var p = v.play(); if (p && p.catch) p.catch(function(){}); }
                  });
                  var selectors = [
                    '.vjs-big-play-button', '.jw-icon-display',
                    '.plyr__control--overlaid', '.play-button',
                    '.play-btn', '#play', '#playBtn', '.btn-play',
                    '[aria-label*="play" i]', '[class*="big-play"]',
                    '[class*="play-button"]', '[class*="play_button"]'
                  ];
                  for (var i = 0; i < selectors.length; i++) {
                    var el = document.querySelector(selectors[i]);
                    if (el) { el.click(); break; }
                  }
                } catch (e) {}
              }, 500);
            })();
        """

        private const val PRIMARY_CLICK_SCRIPT = """
            (function() {
              if (window.__blastPrimaryClick) return;
              window.__blastPrimaryClick = true;
              var tries = 0;
              var timer = setInterval(function() {
                tries++;
                if (tries > 50) { clearInterval(timer); return; }
                try {
                  var cont = document.getElementById('nm-ext-continue');
                  if (cont) cont.click();
                  var srv = document.querySelector('[data-srv="1"], [data-pick="1"]');
                  if (srv) srv.click();
                  var play = document.getElementById('nmw-play') ||
                    document.querySelector('.nmw-play, [class*="big-play"]');
                  if (play) play.click();
                  document.querySelectorAll('video').forEach(function(v) {
                    v.muted = true;
                    if (v.paused) { var p = v.play(); if (p && p.catch) p.catch(function(){}); }
                  });
                } catch (e) {}
              }, 500);
            })();
        """
    }

    private val headers = mapOf(
        "User-Agent" to "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0 Mobile Safari/537.36",
        "Referer" to "$mainUrl/"
    )

    // Section data is the exact discover query for that section, so paging
    // (See All) always continues the same feed. Platform strings must match
    // the API exactly: a wrong platform silently returns unfiltered results.
    override val mainPage = mainPageOf(
        "curated-rail:indian" to "Latest Indian Films",
        "curated-rail:bollywood" to "Bollywood",
        "curated-rail:south" to "South Hindi Dub",
        "platform=PrimeVideo&type=movie&sort=release" to "Latest Movie Releases",
        "platform=PrimeVideo&type=tv&sort=release" to "Latest Web Series Releases",
        "platform=PrimeVideo&type=movie&sort=popularity" to "Popular Movies",
        "platform=PrimeVideo&type=tv&sort=popularity" to "Popular Series",
        "platform=PrimeVideo&type=movie&sort=rating" to "Top Rated Movies",
        "platform=PrimeVideo&type=tv&sort=rating" to "Top Rated Series",
        "platform=PrimeVideo&type=movie&year_from=2024&sort=popularity" to "Recent Hits",
        "platform=PrimeVideo&type=movie&genre=28&sort=popularity" to "Action Movies",
        "platform=PrimeVideo&type=movie&genre=35&sort=popularity" to "Comedy Movies",
        "platform=PrimeVideo&type=movie&genre=18&sort=popularity" to "Drama Movies",
        "platform=PrimeVideo&type=movie&genre=53&sort=popularity" to "Thriller Movies",
        "platform=PrimeVideo&type=movie&genre=10749&sort=popularity" to "Romance Movies",
        "platform=PrimeVideo&type=movie&genre=27&sort=popularity" to "Horror Movies",
        "platform=PrimeVideo&type=movie&genre=878&sort=popularity" to "Sci-Fi Movies",
        "platform=PrimeVideo&type=movie&genre=16&sort=popularity" to "Animated Movies",
        "platform=PrimeVideo&type=movie&genre=10751&sort=popularity" to "Family Movies",
        "platform=PrimeVideo&type=movie&genre=80&sort=popularity" to "Crime Movies",
        "platform=PrimeVideo&type=movie&genre=12&sort=popularity" to "Adventure Movies",
        "platform=PrimeVideo&type=movie&genre=14&sort=popularity" to "Fantasy Movies",
        "platform=PrimeVideo&type=movie&genre=9648&sort=popularity" to "Mystery Movies",
        "platform=PrimeVideo&type=movie&genre=99&sort=popularity" to "Documentary Movies",
        "platform=PrimeVideo&type=tv&genre=10759&sort=popularity" to "Action & Adventure Series",
        "platform=PrimeVideo&type=tv&genre=35&sort=popularity" to "Comedy Series",
        "platform=PrimeVideo&type=tv&genre=18&sort=popularity" to "Drama Series",
        "platform=PrimeVideo&type=tv&genre=80&sort=popularity" to "Crime Series",
        "platform=PrimeVideo&type=tv&genre=9648&sort=popularity" to "Mystery Series",
        "platform=PrimeVideo&type=tv&genre=10765&sort=popularity" to "Sci-Fi & Fantasy Series",
        "platform=PrimeVideo&type=tv&genre=16&sort=popularity" to "Animated Series",
        "platform=PrimeVideo&type=tv&genre=10751&sort=popularity" to "Family Series",
        "platform=PrimeVideo&type=tv&genre=99&sort=popularity" to "Documentary Series",
        "platform=PrimeVideo&type=tv&country=IN&sort=popularity" to "Indian Series",
        "platform=PrimeVideo&type=tv&country=KR&sort=popularity" to "Korean Series",
        "platform=PrimeVideo&type=tv&country=JP&sort=popularity" to "Japanese Series",
        "platform=PrimeVideo&type=movie&year_to=2009&sort=popularity" to "Classics"
    )

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        if (request.data == "curated-trending") {
            if (page > 1) return newHomePageResponse(emptyList(), false)
            val lists = mutableListOf<HomePageList>()
            runCatching {
                val curated = app.get(
                    "$mainUrl/api/catalog/curated/trending",
                    headers = headers
                ).parsed<CuratedResponse>()
                // Website arrangement: headline rails first, then
                // Bollywood / Hollywood / South Indian Hits, then
                // genre rails. "Indian Originals" is aoneroom-direct
                // (negative ids, CAM copies, no TMDB playback route)
                // and "Coming Soon" is unreleased: both excluded
                // honestly instead of shown broken.
                val order = listOf(
                    "Top 10 Today", "Trending Now", "Latest Release",
                    "Hot New Releases", "Bollywood", "Hollywood",
                    "South Indian Hits", "Action Movies", "Drama Series",
                    "Comedy", "Thrillers", "Sci-Fi", "Romance", "Horror",
                    "Animation & Family"
                )
                val rails = curated.rails.orEmpty()
                    .filter { it.title in order }
                    .sortedBy { order.indexOf(it.title) }
                for (rail in rails) {
                    val clean = rail.items.orEmpty().filter { item ->
                        (item.tmdbId ?: 0) > 0 &&
                            item.source != "aoneroom-direct" &&
                            !(item.title?.contains("[CAM]", ignoreCase = true) ?: false)
                    }
                    val items = filterItemsByLanguage(clean)
                        .mapNotNull { it.toSearchResponse() }
                    if (items.isNotEmpty()) {
                        lists += HomePageList(rail.title ?: "Trending", items)
                    }
                }
            }
            return newHomePageResponse(lists, false)
        }

        if (request.data.startsWith("curated-section:") || request.data == "bengali-rail") {
            if (page > 1) return newHomePageResponse(request, emptyList(), false)
            val items = try {
                if (request.data == "bengali-rail") {
                    // Bengali-original titles verified live per title:
                    // seed searches find candidates, the title endpoint
                    // must prove originalLanguage=bn. No fake rail.
                    val seeds = listOf(
                        "Bohurupi", "Khadaan", "Projapati", "Dawshom Awbotaar",
                        "Double Feluda", "Byomkesh", "Baishe Srabon",
                        "Chander Pahar", "Amazon Obhijan", "Kishmish",
                        "Belashuru", "Tonic", "Haami", "Goynar Baksho",
                        "Feluda", "Projapoti"
                    )
                    withTimeoutOrNull(20_000L) {
                        coroutineScope {
                            val found = seeds.chunked(4).flatMap { chunk ->
                                chunk.map { seed ->
                                    async {
                                        val encoded = URLEncoder.encode(seed, "UTF-8")
                                        runCatching {
                                            app.get(
                                                "$mainUrl/api/catalog/search-hybrid?q=$encoded",
                                                headers = headers
                                            ).parsed<SearchResponseDto>().items.orEmpty()
                                                .take(3)
                                        }.getOrDefault(emptyList())
                                    }
                                }.map { it.await() }
                            }.flatten()
                                .filter { (it.tmdbId ?: 0) > 0 }
                                .distinctBy { "${it.type}:${it.tmdbId}" }
                            found.chunked(6).flatMap { chunk ->
                                chunk.map { item ->
                                    async {
                                        val id = item.tmdbId ?: return@async null
                                        val type = if (item.type == "tv") "tv" else "movie"
                                        val details = titleDetails(type, id)
                                            ?: return@async null
                                        if (details.originalLanguage?.lowercase() != "bn") {
                                            return@async null
                                        }
                                        item
                                    }
                                }.map { it.await() }
                            }.filterNotNull()
                        }
                    }.orEmpty()
                } else {
                    // Website curated rails as their own top sections
                    // (Bollywood / South Hindi Dub / Hollywood), fetched
                    // live on every open so new website content appears
                    // automatically in the right section.
                    val railTitle = when (request.data) {
                        "curated-section:bollywood" -> "Bollywood"
                        "curated-section:south" -> "South Indian Hits"
                        else -> "Hollywood"
                    }
                    val curated = app.get(
                        "$mainUrl/api/catalog/curated/trending",
                        headers = headers
                    ).parsed<CuratedResponse>()
                    val clean = curated.rails.orEmpty()
                        .firstOrNull { it.title == railTitle }
                        ?.items.orEmpty()
                        .filter { item ->
                            (item.tmdbId ?: 0) > 0 &&
                                item.source != "aoneroom-direct" &&
                                !(item.title?.contains("[CAM]", ignoreCase = true) ?: false)
                        }
                    filterItemsByLanguage(clean)
                }
            } catch (e: Exception) {
                emptyList()
            }
            return newHomePageResponse(
                request,
                items.mapNotNull { it.toSearchResponse() },
                false
            )
        }
        if (request.data.startsWith("curated-rail:")) {
            if (page > 1) return newHomePageResponse(request, emptyList(), false)
            // Curated website rails scoped to THIS platform by proven
            // membership checks (Latest Bollywood on Netflix, Latest
            // Indian Films on Prime Video, anime picks on
            // Crunchyroll): a title shows only if it truly belongs
            // to this provider and passes the language rule.
            val sourceRails = when (request.data) {
                "curated-rail:south" -> listOf("South Indian Hits")
                "curated-rail:bollywood", "curated-rail:indian" ->
                    listOf("Bollywood")
                else -> listOf("Animation & Family")
            }
            val items = try {
                val curated = app.get(
                    "$mainUrl/api/catalog/curated/trending",
                    headers = headers
                ).parsed<CuratedResponse>()
                val candidates = curated.rails.orEmpty()
                    .filter { it.title in sourceRails }
                    .flatMap { it.items.orEmpty() }
                    .filter { (it.tmdbId ?: 0) > 0 && it.source != "aoneroom-direct" }
                    .distinctBy { "${it.type}:${it.tmdbId}" }
                withTimeoutOrNull(20_000L) {
                    coroutineScope {
                        candidates.chunked(4).flatMap { chunk ->
                            chunk.map { item ->
                                async {
                                    val id = item.tmdbId ?: return@async null
                                    val type = if (item.type == "tv") "tv" else "movie"
                                    val details = titleDetails(type, id)
                                        ?: return@async null
                                    if (!languagePasses(details)) {
                                        return@async null
                                    }
                                    if (!belongsToProvider(item, details)) {
                                        return@async null
                                    }
                                    item
                                }
                            }.map { it.await() }
                        }.filterNotNull()
                    }
                }.orEmpty()
            } catch (e: Exception) {
                emptyList()
            }
            return newHomePageResponse(
                request,
                items.mapNotNull { it.toSearchResponse() },
                false
            )
        }
        val currentYear = java.util.Calendar.getInstance()
            .get(java.util.Calendar.YEAR)
        val discoverQuery = if (request.data.contains("sort=release") &&
            !request.data.contains("year_to=")
        ) {
            "${request.data}&year_to=$currentYear"
        } else {
            request.data
        }
        val discover = app.get(
            "$mainUrl/api/catalog/discover?$discoverQuery&page=$page",
            headers = headers
        ).parsed<DiscoverResponse>()
        val requestedPlatform = Regex("platform=([^&]+)").find(request.data)?.groupValues?.get(1)
        if (requestedPlatform != null && discover.platform != requestedPlatform) {
            return newHomePageResponse(request, emptyList(), false)
        }
        val items = filterItemsByLanguage(
            discover.items.orEmpty().filter { item ->
                (item.year?.toIntOrNull() ?: currentYear) <= currentYear
            }
        ).mapNotNull { it.toSearchResponse() }
        val hasNext = page < (discover.totalPages ?: page)
        return newHomePageResponse(request, items, hasNext)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        return search(query, 1)?.items.orEmpty()
    }

    override suspend fun search(query: String, page: Int): SearchResponseList {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val response = app.get(
            "$mainUrl/api/catalog/search-hybrid?q=$encoded&page=$page",
            headers = headers
        ).parsed<SearchResponseDto>()
        // search-hybrid is global (same Dhoom 3 from every provider).
        // Keep only candidates proven to belong to THIS platform and
        // proven to have Hindi/Bengali/English audio.
        val candidates = response.items.orEmpty()
            .filter { (it.tmdbId ?: 0) > 0 }
            .distinctBy { "${it.type}:${it.tmdbId}" }
            .take(20)
        val items = try {
            withTimeoutOrNull(20_000L) {
                coroutineScope {
                    candidates.chunked(4).flatMap { chunk ->
                        chunk.map { item ->
                            async {
                                val id = item.tmdbId?.takeIf { it > 0 }
                                    ?: return@async null
                                val type = if (item.type == "tv") "tv" else "movie"
                                val details = titleDetails(type, id)
                                    ?: return@async null
                                val corners = item.variants.orEmpty()
                                    .mapNotNull { it.corner?.lowercase() }.toSet()
                                val languageOk = languagePasses(details) ||
                                    corners.any {
                                        it in setOf("hindi", "bengali", "english")
                                    }
                                if (!languageOk) return@async null
                                titleLanguageCache["$type:$id"] = true
                                if (!belongsToProvider(item, details)) {
                                    return@async null
                                }
                                item.toSearchResponse()
                            }
                        }.map { it.await() }
                    }.filterNotNull()
                }
            }
        } catch (e: Exception) {
            null
        }.orEmpty()
        return newSearchResponseList(items, page < (response.totalPages ?: page))
    }

    override suspend fun quickSearch(query: String): List<SearchResponse> = search(query)

    override suspend fun load(url: String): LoadResponse? {
        val match = Regex("""/title/(movie|tv)/(\d+)""").find(url) ?: return null
        val type = match.groupValues[1]
        val id = match.groupValues[2]
        val details = app.get(
            "$mainUrl/api/catalog/title/$type/$id",
            headers = headers
        ).parsed<TitleResponse>()
        val title = details.title ?: return null
        val recommendations = details.recommendations.orEmpty()
            .mapNotNull { it.toSearchResponse() }
        val actors = details.cast.orEmpty().mapNotNull { cast ->
            cast.name?.let { ActorData(Actor(it, cast.photo), roleString = cast.character) }
        }
        val tags = details.genres.orEmpty().mapNotNull { it.name }

        return if (type == "movie") {
            newMovieLoadResponse(title, url, TvType.Movie, "movie:$id") {
                posterUrl = details.poster?.upgradePoster()
                backgroundPosterUrl = details.backdrop
                year = details.year?.toIntOrNull()
                plot = details.overview
                this.tags = tags
                duration = details.runtime
                score = details.rating?.takeIf { it > 0 }?.let { Score.from10(it) }
                this.actors = actors
                this.recommendations = recommendations
                contentRating = details.certification?.rating
            }
        } else {
            val episodes = mutableListOf<Episode>()
            val seasons = details.seasons.orEmpty()
                .filter { (it.seasonNumber ?: 0) > 0 }
            if (seasons.isEmpty()) {
                val seasonNumber = details.initialSeason ?: 1
                episodes += details.initialEpisodes.orEmpty()
                    .map { it.toEpisode(id, seasonNumber) }
            } else {
                for (season in seasons) {
                    val seasonNumber = season.seasonNumber ?: continue
                    val seasonEpisodes = if (seasonNumber == details.initialSeason &&
                        !details.initialEpisodes.isNullOrEmpty()
                    ) {
                        details.initialEpisodes
                    } else {
                        runCatching {
                            app.get(
                                "$mainUrl/api/catalog/season/$id/$seasonNumber",
                                headers = headers
                            ).parsed<SeasonResponse>().episodes
                        }.getOrNull()
                    }
                    episodes += seasonEpisodes.orEmpty()
                        .map { it.toEpisode(id, seasonNumber) }
                }
            }
            newTvSeriesLoadResponse(title, url, TvType.TvSeries, episodes) {
                posterUrl = details.poster?.upgradePoster()
                backgroundPosterUrl = details.backdrop
                year = details.year?.toIntOrNull()
                plot = details.overview
                this.tags = tags
                score = details.rating?.takeIf { it > 0 }?.let { Score.from10(it) }
                this.actors = actors
                this.recommendations = recommendations
                contentRating = details.certification?.rating
                seasonNames = seasons.mapNotNull { season ->
                    season.seasonNumber?.let { SeasonData(it, season.name) }
                }
            }
        }
    }

    // Servers: proven Moonflix and PlayAPI first, unchanged. Then
    // Vidrift (directly extractable), the Primary route (verified on
    // this device with playback-identical headers), and finally the
    // remaining embed servers through an on-device WebView that loads
    // the real player on the user's own network and intercepts its
    // stream request. Every emitted link is verified at load time, so
    // a shown server plays; dead or unverifiable sources are hidden
    // instead of shown broken. Each later stage is hard-bounded and
    // fully guarded, so it can never delay or break Moonflix/PlayAPI
    // emission, which has already happened before they start.

    // ---- Content language + platform-scoped search ----
    // Discover/search list items carry NO language fields (verified
    // live: language/original_language/audio params are ignored), so
    // exact Hindi/Bengali/English content filtering needs the title
    // endpoint's catalog.audioLangs / originalLanguage per title.
    // Results are cached per provider instance; rails repeat titles.
    private val titleLanguageCache =
        java.util.concurrent.ConcurrentHashMap<String, Boolean>()
    private val membershipCache =
        java.util.concurrent.ConcurrentHashMap<String, Boolean>()

    private fun languagePasses(details: TitleResponse): Boolean {
        val langs = details.catalog?.audioLangs.orEmpty()
            .map { it.lowercase() }.toSet()
        if (langs.any { it in setOf("hindi", "bengali", "english") }) return true
        return details.originalLanguage?.lowercase() in setOf("hi", "bn", "en")
    }

    private suspend fun titleDetails(type: String, id: Int): TitleResponse? = try {
        withTimeoutOrNull(8_000L) {
            app.get("$mainUrl/api/catalog/title/$type/$id", headers = headers, timeout = 8)
                .parsed<TitleResponse>()
        }
    } catch (e: Exception) {
        null
    }

    private suspend fun itemLanguagePasses(item: ItemDto): Boolean {
        val id = item.tmdbId?.takeIf { it > 0 } ?: return false
        val type = if (item.type == "tv") "tv" else "movie"
        val key = "$type:$id"
        titleLanguageCache[key]?.let { return it }
        // Search variants already name some audio languages.
        val corners = item.variants.orEmpty()
            .mapNotNull { it.corner?.lowercase() }.toSet()
        if (corners.any { it in setOf("hindi", "bengali", "english") }) {
            titleLanguageCache[key] = true
            return true
        }
        val details = titleDetails(type, id) ?: return false
        val passes = languagePasses(details)
        titleLanguageCache[key] = passes
        return passes
    }

    // Keep only titles proven to have Hindi/Bengali/English audio.
    // Bounded parallel checks; on timeout only already-proven titles
    // are kept, never unproven ones.
    private suspend fun filterItemsByLanguage(items: List<ItemDto>): List<ItemDto> {
        if (items.isEmpty()) return items
        val checked = try {
            withTimeoutOrNull(9_000L) {
                coroutineScope {
                    items.chunked(10).flatMap { chunk ->
                        chunk.map { item ->
                            async { if (itemLanguagePasses(item)) item else null }
                        }.map { it.await() }
                    }.filterNotNull()
                }
            }
        } catch (e: Exception) {
            null
        }
        if (checked != null) return checked
        return items.filter { item ->
            val id = item.tmdbId ?: return@filter false
            val type = if (item.type == "tv") "tv" else "movie"
            titleLanguageCache["$type:$id"] == true
        }
    }

    // This provider's platform, from its own rails (null = combined
    // catalog provider, where every title belongs).
    private fun providerPlatform(): String? =
        mainPage.firstNotNullOfOrNull { rail ->
            Regex("""platform=([^&]+)""").find(rail.data)?.groupValues?.get(1)
        }

    private fun isKidsProvider(): Boolean =
        providerPlatform() == null &&
            mainPage.any { it.data.contains("genre=10751") }

    // Platform membership, proven live: search-hybrid is global and
    // discover ignores query params, but discover scoped by
    // platform+type+year+genre is a 1-6 page set that either contains
    // the title or does not (Dhoom 3: Netflix only). Cached.
    private suspend fun belongsToProvider(
        item: ItemDto,
        details: TitleResponse
    ): Boolean {
        val platform = providerPlatform()
        val kids = isKidsProvider()
        if (platform == null && !kids) return true
        val id = item.tmdbId?.takeIf { it > 0 } ?: return false
        val type = if (item.type == "tv") "tv" else "movie"
        val cacheKey = "${platform ?: "kids"}:$type:$id"
        membershipCache[cacheKey]?.let { return it }
        val year = (details.year ?: item.year)?.toIntOrNull()
        val genre = details.genres.orEmpty().firstOrNull()?.id
        var page = 1
        var totalPages = 1
        var found = false
        while (page <= totalPages && page <= 16) {
            val query = buildString {
                append("$mainUrl/api/catalog/discover?type=$type&page=$page&sort=popularity")
                if (platform != null) append("&platform=$platform")
                if (kids) append("&genre=${if (type == "tv") 10751 else 10751}")
                else if (genre != null) append("&genre=$genre")
                if (year != null) append("&year_from=$year&year_to=$year")
            }
            val discover = try {
                withTimeoutOrNull(8_000L) {
                    app.get(query, headers = headers, timeout = 8)
                        .parsed<DiscoverResponse>()
                }
            } catch (e: Exception) {
                null
            } ?: break
            if (platform != null && discover.platform != platform) break
            totalPages = discover.totalPages ?: 1
            if (discover.items.orEmpty().any { it.tmdbId == id }) {
                found = true
                break
            }
            page++
        }
        membershipCache[cacheKey] = found
        return found
    }

    // Link metadata captured at creation (serverLink) so loadLinks can
    // filter/order/dedupe before anything reaches the app. Identity-keyed:
    // each ExtractorLink instance carries its own entry.
    private data class LinkMeta(val server: String, val language: String?, val quality: Int)
    private val linkMeta = java.util.Collections.synchronizedMap(
        java.util.IdentityHashMap<ExtractorLink, LinkMeta>()
    )

    private data class VerifiedMaster(val heights: List<Int>, val languages: List<String>)

    // Samim's language rule: Hindi first, Bengali second, English third.
    // Any other KNOWN language is dropped; unknown language is kept only
    // in a small capped set after the known ones, clearly labelled.
    private fun languageRank(language: String?): Int = when (language) {
        "Hindi" -> 0
        "Bengali" -> 1
        "English" -> 2
        null -> 3
        else -> 4
    }

    private fun normalizeLanguage(raw: String?): String? {
        val value = raw?.trim()?.lowercase()?.substringBefore('-')?.substringBefore(' ')
            ?.takeIf { it.isNotBlank() } ?: return null
        return when (value) {
            "hi", "hin", "hindi" -> "Hindi"
            "bn", "ben", "bengali", "bangla" -> "Bengali"
            "en", "eng", "english" -> "English"
            else -> value.replaceFirstChar { it.uppercase() }
        }
    }

    // Best language a master offers under Samim's rule. A multi-audio
    // master containing Hindi is a Hindi link (the player's preferred
    // audio language selects the Hindi track); a master with only other
    // languages returns that language so the caller drops it.
    private fun bestLanguage(languages: List<String>): String? {
        if (languages.isEmpty()) return null
        return languages.minByOrNull { languageRank(it) }
    }

    private fun audioLanguagesFromMaster(playlist: String): List<String> {
        val languages = mutableListOf<String>()
        for (line in playlist.lineSequence()) {
            if (!line.startsWith("#EXT-X-MEDIA") || !line.contains("TYPE=AUDIO")) continue
            val name = Regex("""NAME="([^"]+)"""").find(line)?.groupValues?.get(1)
            val code = Regex("""LANGUAGE="([^"]+)"""").find(line)?.groupValues?.get(1)
            // NAME is often "1. English" / "2. Hindi": strip numbering.
            val cleaned = name?.replace(Regex("""^\d+\.\s*"""), "")
            val language = normalizeLanguage(cleaned) ?: normalizeLanguage(code)
            if (language != null && language !in languages) languages.add(language)
        }
        return languages
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val parts = data.split(":")
        val type = parts.getOrNull(0) ?: return false
        val id = parts.getOrNull(1) ?: return false
        val season = parts.getOrNull(2)
        val episode = parts.getOrNull(3)

        // Collect everything first, emit ONCE at the end, sorted.
        // Emitting link-by-link while playback had already started (and
        // opening the server list then) crashed the app, and completion
        // order buried Hindi links under dozens of others.
        val collected = java.util.Collections.synchronizedList(
            mutableListOf<Pair<ExtractorLink, LinkMeta>>()
        )
        // Two-phase emit: the FIRST verified Hindi/Bengali link goes to
        // the app immediately so fast-play starts without waiting for
        // the slowest stage; everything else follows in ONE sorted
        // batch. (Continuous link-by-link emission during playback
        // crashed the app before; two emissions do not.)
        val earlyEmitted = java.util.concurrent.atomic.AtomicReference<ExtractorLink?>(null)
        val camPattern = Regex(
            "(?i)(\\bCAM\\b|HDCAM|HDTS|\\bTSRIP\\b|TELESYNC|HALL[ -]?PRINT|\\[CAM\\])"
        )
        val collectCallback: (ExtractorLink) -> Unit = { link ->
            val meta = synchronized(linkMeta) { linkMeta.remove(link) }
                ?: LinkMeta(link.name, null, link.quality)
            // CAM / hall-print links never show, from any server.
            if (!camPattern.containsMatchIn(link.name) &&
                !camPattern.containsMatchIn(meta.server)
            ) {
                collected.add(link to meta)
                if (languageRank(meta.language) <= 1 &&
                    earlyEmitted.compareAndSet(null, link)
                ) {
                    try {
                        callback(link)
                    } catch (e: Exception) {
                        // Early emit never blocks collection.
                    }
                }
            }
        }
        val collectedSubs = java.util.Collections.synchronizedList(mutableListOf<SubtitleFile>())
        val collectSubtitles: (SubtitleFile) -> Unit = { sub -> collectedSubs.add(sub) }

        suspend fun stage(capMs: Long, block: suspend () -> Boolean): Boolean = try {
            withTimeoutOrNull(capMs) { block() } ?: false
        } catch (e: Exception) {
            false
        }
        var moonflix = false
        var playApi = false
        var vidrift = false
        var vidly = false
        var vidbolt = false
        var vumeto = false
        var primary = false
        var webView = false
        withTimeoutOrNull(24_000L) {
            coroutineScope {
                val watchDeferred = async {
                    try {
                        fetchWatchContext(type, id, season, episode)
                    } catch (e: Exception) {
                        null
                    }
                }
                // Direct stages concurrently; every cap INCLUDES
                // verification, so no stage is cut mid-verification
                // (that silently ate Moonflix/CastleTV links before).
                val jobs = mutableListOf<kotlinx.coroutines.Deferred<Unit>>()
                jobs += async { moonflix = stage(12_000L) { loadMoonflixLinks(type, id, season, episode, collectCallback) } }
                jobs += async { playApi = stage(18_000L) { loadPlayApiLinks(type, id, season, episode, collectCallback) } }
                jobs += async { vidrift = stage(10_000L) { loadVidriftLinks(type, id, season, episode, collectSubtitles, collectCallback) } }
                jobs += async { vidly = stage(18_000L) { loadVidlyLinks(type, id, season, episode, collectCallback) } }
                jobs += async { vidbolt = stage(12_000L) { loadVidboltLinks(type, id, season, episode, collectCallback) } }
                jobs += async { vumeto = stage(16_000L) { loadVumetoLinks(type, id, season, episode, collectCallback) } }
                jobs += async {
                    val watch = watchDeferred.await()
                    if (watch != null) {
                        primary = stage(12_000L) {
                            loadPrimaryLinks(type, id, season, episode, watch, collectSubtitles, collectCallback)
                        }
                    }
                }
                jobs.forEach { it.await() }

                // WebView stages (VidGold/HDPlay + failed directs) run
                // ONLY when direct stages found no Hindi/Bengali link,
                // and strictly one WebView at a time. Running up to
                // eight WebViews concurrently during playback was a
                // crash/memory hazard; their language is unknown anyway.
                val hasPreferred = synchronized(collected) {
                    collected.any { languageRank(it.second.language) <= 1 }
                }
                if (!hasPreferred) {
                    val watch = try {
                        withTimeoutOrNull(3_000L) { watchDeferred.await() }
                    } catch (e: Exception) {
                        null
                    }
                    webView = stage(14_000L) {
                        loadWebViewServers(
                            type, id, season, episode, watch,
                            includeVidrift = !vidrift,
                            includeVidly = !vidly,
                            includeVidbolt = !vidbolt,
                            includeVumeto = !vumeto,
                            includePlayApi = !playApi,
                            callback = collectCallback
                        )
                    }
                    if (!primary && watch != null) {
                        val primaryWebView = stage(10_000L) {
                            loadPrimaryWebView(watch, collectCallback)
                        }
                        if (primaryWebView) primary = true
                    }
                }
            }
        }

        // Filter, dedupe, cap and order: Hindi, Bengali, English, then a
        // small unknown-language set. Other known languages never show.
        val serverPriority = listOf(
            "Moonflix", "CastleTV", "Primary", "Vidrift", "Vidly",
            "Vidbolt", "Vumeto", "VidGold", "HDPlay"
        )
        fun priority(server: String): Int {
            val index = serverPriority.indexOfFirst { server.startsWith(it) }
            return if (index >= 0) index else serverPriority.size
        }
        val snapshot = synchronized(collected) { collected.toList() }
        val known = snapshot.filter { languageRank(it.second.language) <= 2 }
        val unknown = snapshot.filter { it.second.language == null }
        val deduped = mutableListOf<Pair<ExtractorLink, LinkMeta>>()
        val seenKeys = mutableSetOf<String>()
        for (item in known.sortedWith(
            compareBy<Pair<ExtractorLink, LinkMeta>> { languageRank(it.second.language) }
                .thenBy { priority(it.second.server) }
                .thenByDescending { it.second.quality }
        )) {
            val meta = item.second
            val key = "${meta.server}|${meta.language}|${meta.quality}"
            if (!seenKeys.add(key)) continue
            // At most 3 qualities per server+language: the highest, a
            // mid (<=720p) and a low (<=480p) when they exist.
            val sameGroup = deduped.filter {
                it.second.server == meta.server && it.second.language == meta.language
            }
            if (sameGroup.size >= 3) continue
            if (sameGroup.size == 1 && meta.quality > 720 &&
                sameGroup.none { it.second.quality <= 720 }
            ) {
                // keep scanning for a mid quality instead of a 2nd high one
                val hasMidLater = known.any {
                    it.second.server == meta.server &&
                        it.second.language == meta.language &&
                        it.second.quality in 481..720
                }
                if (hasMidLater) continue
            }
            deduped.add(item)
        }
        val unknownKept = mutableListOf<Pair<ExtractorLink, LinkMeta>>()
        for (item in unknown.sortedWith(
            compareBy<Pair<ExtractorLink, LinkMeta>> { priority(it.second.server) }
                .thenByDescending { it.second.quality }
        )) {
            if (unknownKept.size >= 8) break
            val meta = item.second
            if (unknownKept.count { it.second.server == meta.server } >= 2) continue
            if (deduped.any {
                    it.second.server == meta.server && it.second.quality == meta.quality
                }
            ) continue
            unknownKept.add(item)
        }
        val ordered = (deduped + unknownKept)
            .filter { it.first !== earlyEmitted.get() }
            .take(36)
        // Subtitles: Bengali + English only, one each, emitted with links.
        val seenSubLangs = mutableSetOf<String>()
        for (sub in synchronized(collectedSubs) { collectedSubs.toList() }) {
            val lang = sub.lang.lowercase()
            val key = when {
                lang.contains("bengali") || lang.contains("bangla") || lang == "bn" -> "bn"
                lang.contains("english") || lang == "en" -> "en"
                else -> continue
            }
            if (!seenSubLangs.add(key)) continue
            try {
                subtitleCallback(sub)
            } catch (e: Exception) {
                // Subtitles never block playback.
            }
        }
        var emitted = earlyEmitted.get() != null
        for ((link, _) in ordered) {
            try {
                callback(link)
                emitted = true
            } catch (e: Exception) {
                // One bad link must not lose the rest.
            }
        }
        return emitted
    }

    private suspend fun loadMoonflixLinks(
        type: String,
        id: String,
        season: String?,
        episode: String?,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val apiUrl = buildString {
            append("https://moon2377-001-site1.itempurl.com/api/stream?tmdb=$id")
            if (type == "tv") {
                append("&s=${season ?: "1"}&e=${episode ?: "1"}")
            } else {
                append("&type=movie")
            }
        }
        // One bounded retry on a network/parse failure only; an explicit
        // available=false answer is final (retrying never refreshed it
        // in live tests).
        var response: MoonflixResponse? = null
        for (attempt in 0..1) {
            response = try {
                app.get(
                    apiUrl,
                    headers = headers + mapOf(
                        "Referer" to "https://player.moonflix.website/",
                        "Origin" to "https://player.moonflix.website"
                    ),
                    timeout = 15
                ).parsed<MoonflixResponse>()
            } catch (e: Exception) {
                null
            }
            if (response != null) break
        }
        if (response == null || response.available == false) return false

        // The player JS also accepts a top-level m3u8_path + _base
        // source when sources[] is empty.
        val allSources = response.sources.orEmpty().toMutableList()
        if (allSources.none { !it.url.isNullOrBlank() } &&
            !response.m3u8Path.isNullOrBlank() && !response.base.isNullOrBlank()
        ) {
            allSources.add(
                MoonflixSourceDto(
                    url = resolveUrl(response.base.trimEnd('/') + "/", response.m3u8Path),
                    quality = null
                )
            )
        }

        val emittedHeights = mutableSetOf<Int>()
        var found = false
        val seenUrls = mutableSetOf<String>()
        for (source in allSources) {
            val url = source.url?.takeIf { it.isNotBlank() } ?: continue
            if (!seenUrls.add(url)) continue
            val verified = verifiedVariantHeights(url, "https://embed.filmu.in/") ?: continue
            val heights = verified.heights
            val language = bestLanguage(verified.languages)
            if (languageRank(language) > 3) continue
            val apiQuality = when {
                source.quality.equals("4K", ignoreCase = true) -> 2160
                else -> source.quality?.filter { it.isDigit() }?.toIntOrNull()
            }
            val linkHeights = heights.ifEmpty { listOfNotNull(apiQuality) }
            if (linkHeights.isEmpty()) {
                // Playable master without RESOLUTION tags and an "Auto"
                // API label: emit once as Auto, never as a fake height.
                if (emittedHeights.add(0)) {
                    callback(serverLink(url, "Moonflix", 0, "Auto", "https://embed.filmu.in/", language))
                    found = true
                }
                continue
            }
            for (height in linkHeights.sortedDescending()) {
                if (!emittedHeights.add(height)) continue
                callback(serverLink(url, "Moonflix", height, "${height}p", "https://embed.filmu.in/", language))
                found = true
            }
        }
        return found
    }

    // PlayAPI (site server 8): main and worker APIs raced in parallel
    // under one total stage deadline. Live sampling: main returns
    // CastleTV far more often (incl. TV) and fast when warm, but can
    // cold-hang; worker is slower and often empty. Racing both with a
    // hard deadline gets main's coverage without the v3 hang pattern:
    // Moonflix is already emitted, and this stage can never run long.
    // Only HLS streams, each verified before emitting.
    private suspend fun loadPlayApiLinks(
        type: String,
        id: String,
        season: String?,
        episode: String?,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val path = if (type == "tv") {
            "api/streams/series/$id?season=${season ?: "1"}&episode=${episode ?: "1"}"
        } else {
            "api/streams/movie/$id"
        }
        val seenUrls = java.util.Collections.synchronizedSet(mutableSetOf<String>())
        val emitted = java.util.Collections.synchronizedSet(mutableSetOf<String>())
        val foundRef = java.util.concurrent.atomic.AtomicBoolean(false)
        suspend fun process(response: PlayApiResponse?) {
            if (response == null) return
            // Hindi/Bengali/English only, preferred languages first,
            // before the cap — a Tamil/Telugu/Kannada block must never
            // push the Hindi stream out of the verified set.
            val streams = response.streams.orEmpty()
                .filter { it.url?.contains(".m3u8") == true }
                .filter { languageRank(serverLabel(it).second) <= 3 }
                .sortedBy { languageRank(serverLabel(it).second) }
                .take(8)
            coroutineScope {
                streams.map { stream ->
                    async {
                        val url = stream.url ?: return@async
                        if (!seenUrls.add(url)) return@async
                        val verified = try {
                            withTimeoutOrNull(6_000L) {
                                verifiedVariantHeights(url, "$mainUrl/")
                            }
                        } catch (e: Exception) {
                            null
                        } ?: return@async
                        val heights = verified.heights
                        val (server, namedLanguage) = serverLabel(stream)
                        val language = namedLanguage ?: bestLanguage(verified.languages)
                        if (languageRank(language) > 3) return@async
                        val apiQuality = stream.quality?.filter { it.isDigit() }?.toIntOrNull()
                            ?: stream.name?.let {
                                Regex("([0-9]{3,4})p").find(it)?.groupValues?.get(1)?.toIntOrNull()
                            }
                        val linkHeights = heights.ifEmpty { listOfNotNull(apiQuality) }
                        if (linkHeights.isEmpty()) {
                            if (emitted.add("$server:0")) {
                                callback(serverLink(url, server, 0, "Auto", "$mainUrl/", language))
                                foundRef.set(true)
                            }
                        } else {
                            for (height in linkHeights.sortedDescending()) {
                                if (!emitted.add("$server:$height")) continue
                                callback(serverLink(url, server, height, "${height}p", "$mainUrl/", language))
                                foundRef.set(true)
                            }
                        }
                    }
                }.forEach { it.await() }
            }
        }
        coroutineScope {
            val main = async {
                val response = try {
                    withTimeoutOrNull(8_000L) {
                        app.get("https://playapi.cyou/$path", headers = headers, timeout = 9)
                            .parsed<PlayApiResponse>()
                    }
                } catch (e: Exception) {
                    null
                }
                process(response)
            }
            val worker = async {
                val response = try {
                    withTimeoutOrNull(8_000L) {
                        app.get(
                            "https://tmdb-embed-api.stayawayx.workers.dev/$path",
                            headers = headers, timeout = 9
                        ).parsed<PlayApiResponse>()
                    }
                } catch (e: Exception) {
                    null
                }
                process(response)
            }
            main.await()
            worker.await()
        }
        return foundRef.get()
    }

    // Vidrift (site server 5): the embed page itself carries a signed
    // HLS master (embedMeta.bigbangUrl) plus subtitle tracks. Proven
    // from a non-browser client for movie and TV (playlist 200, first
    // segment real fMP4 bytes). Verified again at load time before
    // emitting, exactly like Moonflix.
    private suspend fun loadVidriftLinks(
        type: String,
        id: String,
        season: String?,
        episode: String?,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val embedUrl = if (type == "tv") {
            "https://embed.vidrift.net/embed/tv/$id/${season ?: "1"}/${episode ?: "1"}?brandColor=e50914"
        } else {
            "https://embed.vidrift.net/embed/movie/$id?brandColor=e50914"
        }
        val page = try {
            app.get(embedUrl, headers = headers, timeout = 15).text
        } catch (e: Exception) {
            return false
        }
        val masters = listOfNotNull(
            Regex(""""bigbangUrl":"([^"]+)"""").find(page)?.groupValues?.get(1),
            Regex(""""bigbangFallback":"([^"]+)"""").find(page)?.groupValues?.get(1)
        ).map { it.replace("\\/", "/") }.distinct()
        var found = false
        val emittedHeights = mutableSetOf<Int>()
        for (master in masters) {
            val verified = try {
                verifiedVariantHeights(master, "https://embed.vidrift.net/")
            } catch (e: Exception) {
                null
            } ?: continue
            val heights = verified.heights
            val language = bestLanguage(verified.languages)
            if (languageRank(language) > 3) continue
            if (heights.isEmpty()) {
                if (emittedHeights.add(0)) {
                    callback(serverLink(master, "Vidrift", 0, "Auto", "https://embed.vidrift.net/", language))
                    found = true
                }
                continue
            }
            for (height in heights.sortedDescending()) {
                if (!emittedHeights.add(height)) continue
                callback(
                    serverLink(
                        master, "Vidrift", height, "${height}p",
                        "https://embed.vidrift.net/", language
                    )
                )
                found = true
            }
            if (found) break
        }
        if (found) {
            // Bengali + English subtitle tracks from the same page.
            val subtitleRegex =
                Regex("""\{"code":"([^"]+)","label":"([^"]+)","lang":"([^"]*)","url":"([^"]+)"\}""")
            val emittedSubs = mutableSetOf<String>()
            for (match in subtitleRegex.findAll(page)) {
                val code = match.groupValues[1]
                val label = match.groupValues[2]
                val lang = match.groupValues[3]
                val url = match.groupValues[4].replace("\\/", "/")
                val isBengali = label.contains("Bengali", ignoreCase = true) ||
                    code.startsWith("bn")
                val isEnglish = lang == "en" || label.startsWith("English")
                if (!isBengali && !isEnglish) continue
                val subLang = if (isBengali) "Bengali" else label
                if (!emittedSubs.add(subLang)) continue
                val absolute = resolveUrl("https://embed.vidrift.net/", url)
                try {
                    subtitleCallback(newSubtitleFile(subLang, absolute) {
                        headers = this@PrimeVideoProvider.headers +
                            ("Referer" to "https://embed.vidrift.net/")
                    })
                } catch (e: Exception) {
                    // Subtitles never block playback.
                }
            }
        }
        return found
    }

    // Vidly (site server 6): fully extractable over plain HTTP. The
    // embed page carries a title-bound token; /api/sources returns an
    // XOR-sealed payload (decoder key read live from the site's own JS
    // chunk, so a key rotation is picked up automatically). Every
    // sub-provider (Edge/Prism/Zephyr/Nimbus/Flux/Citadel/Ember/Comet)
    // is queried in parallel and each stream is verified with the
    // exact headers it will be emitted with: some CDNs require the
    // vidly.pro referer, others reject it, so both are tried and only
    // the passing variant is shown.
    private suspend fun loadVidlyLinks(
        type: String,
        id: String,
        season: String?,
        episode: String?,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val pageUrl = if (type == "tv") {
            "https://vidly.pro/tv/$id/${season ?: "1"}/${episode ?: "1"}?color=e50914"
        } else {
            "https://vidly.pro/movie/$id?color=e50914"
        }
        val page = try {
            app.get(pageUrl, headers = headers, timeout = 15).text
        } catch (e: Exception) {
            return false
        }
        val token = Regex("""\\?"token\\?":\\?"([^"\\]+)\\?"""")
            .find(page)?.groupValues?.get(1) ?: return false
        val key = vidlyDecoderKey(page, pageUrl) ?: return false
        val providers = listOf(
            "orbit", "zephyr", "prism", "nimbus",
            "flux", "citadel", "ember", "comet"
        )
        val payloads = try {
            withTimeoutOrNull(9_000L) {
                coroutineScope {
                    providers.map { provider ->
                        async {
                            val apiUrl = buildString {
                                append("https://vidly.pro/api/sources?kind=$type")
                                append("&provider=$provider&t=$token&tmdb=$id")
                                if (type == "tv") {
                                    append("&s=${season ?: "1"}&e=${episode ?: "1"}")
                                }
                            }
                            try {
                                val body = app.get(
                                    apiUrl,
                                    headers = headers + ("Referer" to pageUrl),
                                    timeout = 15
                                ).text.trim()
                                if (body.startsWith("v1.")) {
                                    decodeVidlyPayload(body, key)
                                } else {
                                    null
                                }
                            } catch (e: Exception) {
                                null
                            }
                        }
                    }.map { it.await() }
                }
            }.orEmpty()
        } catch (e: Exception) {
            emptyList()
        }
        val foundRef = java.util.concurrent.atomic.AtomicBoolean(false)
        val seenUrls = java.util.Collections.synchronizedSet(mutableSetOf<String>())
        val objectRegex = Regex("""\{[^{}]*"url"\s*:\s*"[^"]+"[^{}]*\}""")
        fun field(obj: String, name: String): String? =
            Regex("\"" + name + "\"\\s*:\\s*\"([^\"]*)\"").find(obj)?.groupValues?.get(1)
        data class VidlyStream(
            val url: String, val type: String, val obj: String, val provider: String
        )
        val streams = mutableListOf<VidlyStream>()
        for ((providerIndex, json) in payloads.withIndex()) {
            if (json.isNullOrBlank()) continue
            for (match in objectRegex.findAll(json)) {
                val obj = match.value
                val url = field(obj, "url")?.replace("\\/", "/") ?: continue
                if (!seenUrls.add(url)) continue
                // Hindi/Bengali/English only: known other languages are
                // dropped before verification, never shown.
                if (languageRank(normalizeLanguage(field(obj, "language"))) > 3) continue
                streams += VidlyStream(
                    url, field(obj, "type")?.lowercase() ?: "", obj,
                    providers.getOrNull(providerIndex) ?: "vidly"
                )
            }
        }
        // Preferred languages verified first, so the cap can never cut
        // the Hindi streams behind English/Tamil/etc. ones.
        streams.sortBy { languageRank(normalizeLanguage(field(it.obj, "language"))) }
        coroutineScope {
            streams.take(24).map { (url, streamType, obj, provider) ->
                async {
                    val qualityLabel = field(obj, "quality") ?: ""
                    val label = field(obj, "label") ?: ""
                    val language = normalizeLanguage(field(obj, "language"))
                    val noReferrer = obj.contains("\"noReferrer\":true") ||
                        obj.contains("\"noReferrer\": true")
                    val quality = when {
                        qualityLabel.equals("4K", ignoreCase = true) -> 2160
                        else -> qualityLabel.filter { it.isDigit() }.toIntOrNull() ?: 0
                    }
                    val displayLabel = when {
                        quality == 2160 -> "2160p"
                        quality > 0 -> "${quality}p"
                        else -> "Auto"
                    }
                    // Recognisable sub-server name; the language goes
                    // in the link name via serverLink, never duplicated
                    // here (the app reads ONE language word from the
                    // name, so a second word breaks its Hindi priority).
                    val server = "Vidly " + provider.replaceFirstChar { it.uppercase() }
                    val referers = if (noReferrer) listOf("") else listOf("https://vidly.pro/", "")
                    for (referer in referers) {
                        val playbackHeaders = if (referer.isBlank()) {
                            mapOf("User-Agent" to USER_AGENT)
                        } else {
                            mapOf("User-Agent" to USER_AGENT, "Referer" to referer)
                        }
                        var masterLanguage: String? = null
                        val verified = try {
                            withTimeoutOrNull(6_000L) {
                                if (streamType == "hls" || url.contains(".m3u8")) {
                                    val master = verifiedVariantHeights(
                                        url, referer, playbackHeaders
                                    )
                                    masterLanguage = master?.let {
                                        bestLanguage(it.languages)
                                    }
                                    master != null
                                } else {
                                    verifyVideoUrl(url, playbackHeaders)
                                }
                            } ?: false
                        } catch (e: Exception) {
                            false
                        }
                        if (!verified) continue
                        val linkLanguage = language ?: masterLanguage
                        if (languageRank(linkLanguage) > 3) continue
                        callback(
                            serverLink(
                                url, server, quality, displayLabel, referer, linkLanguage,
                                if (streamType == "hls" || url.contains(".m3u8")) {
                                    ExtractorLinkType.M3U8
                                } else {
                                    ExtractorLinkType.VIDEO
                                },
                                playbackHeaders
                            )
                        )
                        foundRef.set(true)
                        break
                    }
                }
            }.forEach { it.await() }
        }
        return foundRef.get()
    }

    private var cachedVidlyKey: String? = null

    private suspend fun vidlyDecoderKey(page: String, pageUrl: String): String? {
        cachedVidlyKey?.let { return it }
        val scriptUrls = Regex("""src="([^"]+\.js)"""")
            .findAll(page)
            .map { it.groupValues[1] }
            .map { if (it.startsWith("http")) it else "https://vidly.pro$it" }
            .distinct()
            .toList()
        // The decoder chunk is the one defining the key; check the
        // likely chunk first, then the rest, bounded.
        val ordered = scriptUrls.sortedByDescending { it.contains("785") }
        for (scriptUrl in ordered.take(10)) {
            val js = try {
                app.get(
                    scriptUrl,
                    headers = headers + ("Referer" to pageUrl),
                    timeout = 10
                ).text
            } catch (e: Exception) {
                continue
            }
            val key = Regex("""let tg="([^"]+)"""").find(js)?.groupValues?.get(1)
            if (!key.isNullOrBlank()) {
                cachedVidlyKey = key
                return key
            }
        }
        return null
    }

    // Port of the site's own payload decoder (FNV-1a seeded keystream,
    // XOR). Verified against live payloads before shipping.
    private fun decodeVidlyPayload(payload: String, key: String): String? = try {
        var encoded = payload.removePrefix("v1.")
        while (encoded.length % 4 != 0) encoded += "="
        val raw = android.util.Base64.decode(
            encoded,
            android.util.Base64.URL_SAFE or android.util.Base64.NO_WRAP
        )
        if (raw.size <= 12) {
            null
        } else {
            val nonce = raw.copyOfRange(0, 12)
            val data = raw.copyOfRange(12, raw.size)
            val seeds = IntArray(4)
            for (index in 0 until 4) {
                var state = (0x811c9dc5L xor ((0x9e3779b9L * index) and 0xffffffffL))
                    .toInt()
                for (ch in key) state = (state xor ch.code) * 0x01000193
                for (byte in nonce) {
                    state = (state xor (byte.toInt() and 0xff)) * 0x01000193
                }
                seeds[index] = state
            }
            var n = seeds[0]
            var s = seeds[1]
            var l = seeds[2]
            var a = seeds[3]
            var r = 0
            for (t in data.indices) {
                if (t % 4 == 0) {
                    var e = n + s
                    n = s xor (s ushr 9)
                    s = l + (l shl 3)
                    a += 1
                    e += a
                    l = ((l shl 21) or (l ushr 11)) + e
                    r = e
                }
                data[t] = (data[t].toInt() xor ((r ushr ((t and 3) * 8)) and 0xff))
                    .toByte()
            }
            String(data, Charsets.UTF_8)
        }
    } catch (e: Exception) {
        null
    }

    // Vidbolt (site server 4): plain HTTP once the embed page is
    // fetched as an iframe navigation (Sec-Fetch headers); it carries
    // a token for /api/resolve, which returns signed HLS masters.
    // Proven for movie and TV; each master is verified before emit.
    private suspend fun loadVidboltLinks(
        type: String,
        id: String,
        season: String?,
        episode: String?,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val pageUrl = if (type == "tv") {
            "https://vidbolt.xyz/tv/$id/${season ?: "1"}/${episode ?: "1"}" +
                "?theme=E50914&autoPlay=true"
        } else {
            "https://vidbolt.xyz/movie/$id?theme=E50914&autoPlay=true"
        }
        val page = try {
            app.get(
                pageUrl,
                headers = headers + mapOf(
                    "Sec-Fetch-Dest" to "iframe",
                    "Sec-Fetch-Mode" to "navigate",
                    "Sec-Fetch-Site" to "cross-site"
                ),
                timeout = 15
            ).text
        } catch (e: Exception) {
            return false
        }
        val token = Regex("""__vbTok="([^"]+)"""").find(page)?.groupValues?.get(1)
            ?: return false
        val apiUrl = if (type == "tv") {
            "https://vidbolt.xyz/api/resolve?type=tv&id=$id" +
                "&season=${season ?: "1"}&episode=${episode ?: "1"}"
        } else {
            "https://vidbolt.xyz/api/resolve?type=movie&id=$id"
        }
        val body = try {
            app.get(
                apiUrl,
                headers = headers + mapOf(
                    "x-vb-token" to token,
                    "Referer" to pageUrl
                ),
                timeout = 20
            ).text
        } catch (e: Exception) {
            return false
        }
        var found = false
        val seenUrls = mutableSetOf<String>()
        val sourceRegex = Regex(
            """"url":"([^"]+)","kind":"([^"]+)","quality":"([^"]*)""""
        )
        for (match in sourceRegex.findAll(body)) {
            val url = match.groupValues[1].replace("\\/", "/")
            val qualityLabel = match.groupValues[3]
            if (!seenUrls.add(url)) continue
            for (referer in listOf("https://vidbolt.xyz/", "")) {
                val playbackHeaders = if (referer.isBlank()) {
                    mapOf("User-Agent" to USER_AGENT)
                } else {
                    mapOf("User-Agent" to USER_AGENT, "Referer" to referer)
                }
                val verified = try {
                    verifiedVariantHeights(url, referer, playbackHeaders)
                } catch (e: Exception) {
                    null
                } ?: continue
                val heights = verified.heights
                val language = bestLanguage(verified.languages)
                if (languageRank(language) > 3) break
                val linkHeights = heights.ifEmpty {
                    listOf(
                        when {
                            qualityLabel.equals("4K", ignoreCase = true) -> 2160
                            else -> qualityLabel.filter { it.isDigit() }
                                .toIntOrNull() ?: 0
                        }
                    )
                }
                for (height in linkHeights.sortedDescending()) {
                    callback(
                        serverLink(
                            url, "Vidbolt", height,
                            if (height > 0) "${height}p" else "Auto",
                            referer, language, ExtractorLinkType.M3U8, playbackHeaders
                        )
                    )
                    found = true
                }
                break
            }
        }
        return found
    }

    // Vumeto (site server 7): the real player host is
    // player.vumeto.live. The embed page carries a session token;
    // /_player/resolve returns HLS sources per sub-provider. All
    // configured sub-providers are queried in parallel with the same
    // session; each source is verified before emitting.
    private suspend fun loadVumetoLinks(
        type: String,
        id: String,
        season: String?,
        episode: String?,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val pageUrl = if (type == "tv") {
            "https://player.vumeto.live/embed/tv/$id/${season ?: "1"}/${episode ?: "1"}"
        } else {
            "https://player.vumeto.live/embed/movie/$id"
        }
        val page = try {
            app.get(
                pageUrl,
                headers = headers + ("Sec-Fetch-Dest" to "iframe"),
                timeout = 15
            ).text
        } catch (e: Exception) {
            return false
        }
        val session = Regex("""name="vumeto-session" content="([^"]+)"""")
            .find(page)?.groupValues?.get(1) ?: return false
        val providers = listOf(
            "stream-library", "uwu", "moviebox-0930",
            "streamm4u", "vidy-miami", "aniembed"
        )
        val bodies = try {
            withTimeoutOrNull(9_000L) {
                coroutineScope {
                    providers.map { provider ->
                        async {
                            val apiUrl = buildString {
                                append("https://player.vumeto.live/_player/resolve")
                                append("?type=$type&id=$id")
                                if (type == "tv") {
                                    append("&season=${season ?: "1"}")
                                    append("&episode=${episode ?: "1"}")
                                }
                                append("&provider=$provider")
                            }
                            try {
                                app.get(
                                    apiUrl,
                                    headers = headers + mapOf(
                                        "X-Vumeto-Session" to session,
                                        "Referer" to pageUrl,
                                        "Sec-Fetch-Dest" to "empty",
                                        "Sec-Fetch-Mode" to "cors",
                                        "Sec-Fetch-Site" to "same-origin"
                                    ),
                                    timeout = 20
                                ).text
                            } catch (e: Exception) {
                                null
                            }
                        }
                    }.map { it.await() }
                }
            }.orEmpty()
        } catch (e: Exception) {
            emptyList()
        }
        var found = false
        val seenUrls = mutableSetOf<String>()
        val sourceRegex = Regex(
            """"url":"([^"]+)".{0,200}?"quality":"([^"]*)".{0,200}?"provider":"([^"]*)"""",
            RegexOption.DOT_MATCHES_ALL
        )
        val providerNames = mapOf(
            "stream-library" to "Astra",
            "uwu" to "Kumo"
        )
        for (body in bodies) {
            if (body.isNullOrBlank()) continue
            for (match in sourceRegex.findAll(body)) {
                val rawUrl = match.groupValues[1].replace("\\/", "/")
                val url = resolveUrl("https://player.vumeto.live/", rawUrl)
                val qualityLabel = match.groupValues[2]
                val provider = match.groupValues[3]
                if (!seenUrls.add(url)) continue
                val server = "Vumeto " + (providerNames[provider] ?: provider)
                for (referer in listOf("https://player.vumeto.live/", "")) {
                    // Relay sources gate on Sec-Fetch-Site: same-origin.
                    val playbackHeaders = if (referer.isBlank()) {
                        mapOf(
                            "User-Agent" to USER_AGENT,
                            "Sec-Fetch-Site" to "same-origin"
                        )
                    } else {
                        mapOf(
                            "User-Agent" to USER_AGENT,
                            "Referer" to referer,
                            "Sec-Fetch-Site" to "same-origin"
                        )
                    }
                    var language: String? = null
                    val heights = try {
                        if (url.contains(".m3u8") || url.contains("index.m3u8")) {
                            val verified = verifiedVariantHeights(
                                url, referer, playbackHeaders
                            )
                            language = verified?.let { bestLanguage(it.languages) }
                            verified?.heights
                        } else if (verifyVideoUrl(url, playbackHeaders)) {
                            emptyList()
                        } else {
                            null
                        }
                    } catch (e: Exception) {
                        null
                    } ?: continue
                    if (languageRank(language) > 3) break
                    val linkHeights = heights.ifEmpty {
                        listOf(
                            qualityLabel.filter { it.isDigit() }.toIntOrNull() ?: 0
                        )
                    }
                    for (height in linkHeights.sortedDescending()) {
                        callback(
                            serverLink(
                                url, server, height,
                                if (height > 0) "${height}p" else "Auto",
                                referer, language,
                                if (url.contains(".m3u8")) {
                                    ExtractorLinkType.M3U8
                                } else {
                                    ExtractorLinkType.VIDEO
                                },
                                playbackHeaders
                            )
                        )
                        found = true
                    }
                    break
                }
            }
        }
        return found
    }

    private data class EmbedServer(
        val number: Int,
        val movieTemplate: String,
        val tvTemplate: String,
        val tag: String
    )

    private data class WatchContext(
        val origin: String,
        val watchUrl: String,
        val embeds: List<EmbedServer>,
        val imdb: String?,
        val embedToken: String?,
        val proxySignature: String?,
        val proxyBase: String?,
        val hdPlayId: String?
    )

    // One watch-page fetch shared by the Primary and WebView stages:
    // server list, imdb id and the embed token live in its dataset.
    private suspend fun fetchWatchContext(
        type: String,
        id: String,
        season: String?,
        episode: String?
    ): WatchContext? {
        // Mirror parity is proven (identical embeds/proxy/API), so it
        // is a safe fallback origin if the main host is unreachable.
        var origin = mainUrl
        var watchUrl = ""
        var page: String? = null
        for (candidate in listOf(mainUrl, "https://netmirrors.vip")) {
            val candidateUrl = buildString {
                append("$candidate/watch-tmdb/$id?type=$type")
                if (type == "tv") append("&se=${season ?: "1"}&ep=${episode ?: "1"}")
            }
            page = try {
                app.get(candidateUrl, headers = headers, timeout = 15).text
            } catch (e: Exception) {
                null
            }
            if (!page.isNullOrBlank() && page.contains("data-embeds")) {
                origin = candidate
                watchUrl = candidateUrl
                break
            }
            page = null
        }
        val pageText = page ?: return null
        fun attribute(name: String): String? =
            Regex("""$name="([^"]*)"""").find(pageText)?.groupValues?.get(1)
                ?.let { htmlUnescape(it) }
        val embedsJson = attribute("data-embeds").orEmpty()
        val embeds = Regex(
            """\{"n":(\d+),"m":"([^"]*)","t":"([^"]*)","tag":"([^"]*)""""
        ).findAll(embedsJson).map { match ->
            EmbedServer(
                number = match.groupValues[1].toIntOrNull() ?: 0,
                movieTemplate = match.groupValues[2].replace("\\/", "/"),
                tvTemplate = match.groupValues[3].replace("\\/", "/"),
                tag = match.groupValues[4]
            )
        }.toList()
        return WatchContext(
            origin = origin,
            watchUrl = watchUrl,
            embeds = embeds,
            imdb = attribute("data-imdb"),
            embedToken = attribute("data-et"),
            proxySignature = attribute("data-px"),
            proxyBase = attribute("data-proxy-base"),
            hdPlayId = attribute("data-hdplay")
        )
    }

    private fun htmlUnescape(value: String): String = value
        .replace("&quot;", "\"")
        .replace("&#34;", "\"")
        .replace("&amp;", "&")
        .replace("&#39;", "'")
        .replace("&lt;", "<")
        .replace("&gt;", ">")

    // Primary (site Server 1): the exact route the site player uses
    // (worker proxy signed with the embed response exp/sig), but every
    // quality is verified ON THIS DEVICE with playback-identical
    // headers (the player forces the desktop USER_AGENT and applies
    // the link headers) before it is shown. A quality that does not
    // answer a Range probe with real video bytes here is hidden, so a
    // shown Primary link plays. Direct CDN links are tried only when
    // no proxy quality verifies.
    private suspend fun loadPrimaryLinks(
        type: String,
        id: String,
        season: String?,
        episode: String?,
        watch: WatchContext,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val token = watch.embedToken ?: return false
        val apiUrl = "${watch.origin}/api/embed-tmdb/$id?type=$type" +
            "&se=${season ?: "1"}&ep=${episode ?: "1"}" +
            "&et=${URLEncoder.encode(token, "UTF-8")}"
        val response = try {
            app.get(apiUrl, headers = headers, timeout = 15).parsed<EmbedResponse>()
        } catch (e: Exception) {
            return false
        }
        if (response.ok != true) return false
        val playbackHeaders = mapOf(
            "User-Agent" to USER_AGENT,
            "Referer" to "${watch.origin}/"
        )
        var found = false

        // HLS/DASH modes, when the API returns them, verified like
        // every other HLS master.
        val hlsUrl = response.m3u8?.takeIf { it.isNotBlank() }
        if (hlsUrl != null) {
            val verified = try {
                verifiedVariantHeights(hlsUrl, "${watch.origin}/", playbackHeaders)
            } catch (e: Exception) {
                null
            }
            val heights = verified?.heights
            val hlsLanguage = verified?.let { bestLanguage(it.languages) }
            if (heights != null && languageRank(hlsLanguage) <= 3) {
                val linkHeights = heights.ifEmpty { listOf(0) }
                for (height in linkHeights.sortedDescending()) {
                    callback(
                        serverLink(
                            hlsUrl, "Primary", height,
                            if (height == 0) "Auto" else "${height}p",
                            "${watch.origin}/", hlsLanguage,
                            ExtractorLinkType.M3U8, playbackHeaders
                        )
                    )
                    found = true
                }
            }
        }

        val streams = response.streams.orEmpty()
            .filter { !it.url.isNullOrBlank() }
            .sortedByDescending { it.resolution?.toString()?.toIntOrNull() ?: 0 }
        val proxyBase = watch.proxyBase?.takeIf { it.isNotBlank() }
        if (proxyBase != null && !response.sig.isNullOrBlank()) {
            for (stream in streams) {
                val quality = stream.resolution?.toString()?.toIntOrNull() ?: continue
                val streamUrl = stream.url ?: continue
                val proxyUrl = buildString {
                    append(proxyBase.trimEnd('/'))
                    append("/?url=")
                    append(URLEncoder.encode(streamUrl, "UTF-8"))
                    append("&exp=${response.exp ?: 0}")
                    append("&sig=${URLEncoder.encode(response.sig, "UTF-8")}")
                }
                if (!verifyVideoUrl(proxyUrl, playbackHeaders)) continue
                callback(
                    serverLink(
                        proxyUrl, "Primary", quality, "${quality}p",
                        "${watch.origin}/", null,
                        ExtractorLinkType.VIDEO, playbackHeaders
                    )
                )
                found = true
            }
        }
        if (!found) {
            for (stream in streams) {
                val quality = stream.resolution?.toString()?.toIntOrNull() ?: continue
                val directUrl = stream.url ?: continue
                if (!verifyVideoUrl(directUrl, playbackHeaders)) continue
                callback(
                    serverLink(
                        directUrl, "Primary Direct", quality, "${quality}p",
                        "${watch.origin}/", null,
                        ExtractorLinkType.VIDEO, playbackHeaders
                    )
                )
                found = true
            }
        }
        if (found) {
            // Captions ride the same proxy; Bengali first, then English.
            val captions = response.captions.orEmpty()
                .filter { !it.url.isNullOrBlank() }
                .sortedBy {
                    when {
                        it.lang.equals("bn", ignoreCase = true) -> 0
                        it.lang.equals("en", ignoreCase = true) -> 1
                        else -> 2
                    }
                }
            val emitted = mutableSetOf<String>()
            for (caption in captions) {
                val lang = caption.name?.takeIf { it.isNotBlank() }
                    ?: caption.lang ?: continue
                if (!emitted.add(lang.lowercase())) continue
                val captionRawUrl = caption.url ?: continue
                val captionUrl = if (proxyBase != null && !response.sig.isNullOrBlank()) {
                    proxyBase.trimEnd('/') + "/?url=" +
                        URLEncoder.encode(captionRawUrl, "UTF-8") +
                        "&exp=${response.exp ?: 0}" +
                        "&sig=${URLEncoder.encode(response.sig, "UTF-8")}"
                } else {
                    captionRawUrl
                }
                try {
                    subtitleCallback(newSubtitleFile(lang, captionUrl) {
                        headers = playbackHeaders
                    })
                } catch (e: Exception) {
                    // Subtitles never block playback.
                }
            }
        }
        return found
    }

    // Range probe with the exact headers playback will send. Only a
    // 200/206 answer that is not an HTML/error page counts as playable.
    private suspend fun verifyVideoUrl(
        url: String,
        requestHeaders: Map<String, String>
    ): Boolean = try {
        val response = app.get(
            url,
            headers = requestHeaders + ("Range" to "bytes=0-4095"),
            timeout = 12
        )
        if (response.code != 200 && response.code != 206) {
            false
        } else {
            val contentType = response.headers["Content-Type"].orEmpty().lowercase()
            // A server ignoring Range answers 200 with the whole file;
            // reading .text would pull it all into memory. A large
            // video body is proof enough without reading it.
            val contentLength = response.headers["Content-Length"]
                ?.toLongOrNull() ?: -1L
            if (response.code == 200 && contentLength > 1_000_000L &&
                !contentType.contains("text/html")
            ) {
                return true
            }
            val head = try {
                response.text.take(64)
            } catch (e: Exception) {
                ""
            }
            !contentType.contains("text/html") &&
                !head.trimStart().startsWith("<") &&
                head.isNotEmpty()
        }
    } catch (e: Exception) {
        false
    }

    // Remaining embed servers through an on-device WebView: the real
    // player loads on the user's own network (residential IP, real
    // browser engine), which is exactly where Samim proved every
    // server plays. The stream request is intercepted, then verified
    // with playback-identical headers before emitting. Each server is
    // independent, hard-timeout bounded and fully guarded.
    private suspend fun loadWebViewServers(
        type: String,
        id: String,
        season: String?,
        episode: String?,
        watch: WatchContext?,
        includeVidrift: Boolean,
        includeVidly: Boolean,
        includeVidbolt: Boolean,
        includeVumeto: Boolean,
        includePlayApi: Boolean,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val servers = webViewServerList(
            type, id, season, episode, watch,
            includeVidrift, includeVidly, includeVidbolt, includeVumeto, includePlayApi
        )
        // One WebView at a time, at most three servers: concurrent
        // WebViews during playback crashed the app.
        var found = false
        for ((label, urls) in servers.take(3)) {
            val ok = try {
                withTimeoutOrNull(12_000L) {
                    loadWebViewServer(
                        label, urls, watch?.watchUrl ?: "$mainUrl/", callback,
                        timeoutMs = 12_000L
                    )
                } ?: false
            } catch (e: Exception) {
                false
            }
            if (ok) found = true
        }
        return found
    }

    private fun webViewServerList(
        type: String,
        id: String,
        season: String?,
        episode: String?,
        watch: WatchContext?,
        includeVidrift: Boolean,
        includeVidly: Boolean,
        includeVidbolt: Boolean,
        includeVumeto: Boolean,
        includePlayApi: Boolean
    ): List<Pair<String, List<String>>> {
        fun fill(template: String): String = template
            .replace("{tmdb}", id)
            .replace("{se}", season ?: "1")
            .replace("{ep}", episode ?: "1")
        val fromWatch = watch?.embeds.orEmpty().mapNotNull { embed ->
            val label = when (embed.number) {
                2 -> "VidGold"
                4 -> if (includeVidbolt) "Vidbolt" else null
                5 -> if (includeVidrift) "Vidrift" else null
                6 -> if (includeVidly) "Vidly" else null
                7 -> if (includeVumeto) "Vumeto" else null
                8 -> if (includePlayApi) "PlayAPI" else null
                11 -> "HDPlay"
                else -> null
            } ?: return@mapNotNull null
            val template = if (type == "tv") embed.tvTemplate else embed.movieTemplate
            val url = when {
                embed.number == 11 -> watch?.hdPlayId?.takeIf { it.isNotBlank() }
                    ?.let { "https://hdplay4u.tv/$it?meta=0" }
                template.isNotBlank() -> fill(template)
                else -> null
            } ?: return@mapNotNull null
            label to url
        }
        val byLabel = fromWatch.toMap().toMutableMap()
        // Fallback templates (site embed list) when the watch page
        // could not be fetched.
        if (byLabel.isEmpty()) {
            byLabel["VidGold"] = fill(
                if (type == "tv") "https://player.vidgold.net/embed/tv/{tmdb}/{se}/{ep}"
                else "https://player.vidgold.net/embed/movie/{tmdb}"
            )
            if (includeVidbolt) byLabel["Vidbolt"] = fill(
                if (type == "tv") "https://vidbolt.xyz/tv/{tmdb}/{se}/{ep}?theme=E50914&autoPlay=true"
                else "https://vidbolt.xyz/movie/{tmdb}?theme=E50914&autoPlay=true"
            )
            if (includeVidly) byLabel["Vidly"] = fill(
                if (type == "tv") "https://vidly.pro/tv/{tmdb}/{se}/{ep}?color=e50914"
                else "https://vidly.pro/movie/{tmdb}?color=e50914"
            )
            if (includeVumeto) byLabel["Vumeto"] = fill(
                if (type == "tv") "https://vumeto.xyz/embed/tv/{tmdb}/{se}/{ep}"
                else "https://vumeto.xyz/embed/movie/{tmdb}"
            )
            if (includeVidrift) {
                byLabel["Vidrift"] = fill(
                    if (type == "tv") "https://embed.vidrift.net/embed/tv/{tmdb}/{se}/{ep}?brandColor=e50914"
                    else "https://embed.vidrift.net/embed/movie/{tmdb}?brandColor=e50914"
                )
            }
            if (includePlayApi) {
                byLabel["PlayAPI"] = fill(
                    if (type == "tv") "https://playapi1.pages.dev/embed/tv/{tmdb}/{se}/{ep}"
                    else "https://playapi1.pages.dev/embed/movie/{tmdb}"
                )
            }
        }
        // HDPlay TV route is not in the site embed list; build it
        // from the IMDb id (proven /series/{imdb}/s-SS/ep-EE route).
        if (!byLabel.containsKey("HDPlay")) {
            val imdb = watch?.imdb?.takeIf { it.isNotBlank() }
            if (imdb != null) {
                byLabel["HDPlay"] = if (type == "tv") {
                    val se = (season ?: "1").padStart(2, '0')
                    val ep = (episode ?: "1").padStart(2, '0')
                    "https://hdplay4u.tv/series/$imdb/s-$se/ep-$ep?embed=1"
                } else {
                    "https://hdplay4u.tv/$imdb?meta=0"
                }
            }
        }
        // Site order: VidGold, HDPlay, Vidbolt, Vidly, Vumeto.
        val order = listOf("VidGold", "HDPlay", "Vidbolt", "Vidrift", "Vidly", "Vumeto", "PlayAPI")
        return order.mapNotNull { label ->
            val rawUrl = byLabel[label] ?: return@mapNotNull null
            // VidGold probing starts on load; autoplay + first server
            // makes the Turnstile pass and source fetch fire at once.
            val url = if (label == "VidGold" && !rawUrl.contains("autoplay")) {
                rawUrl + (if (rawUrl.contains("?")) "&" else "?") +
                    "autoplay=true&server=Aurum"
            } else {
                rawUrl
            }
            val alternates = when (label) {
                // Alternate hosts: Vidbolt from the site player's
                // message-origin allowlist; VidGold mirrors share the
                // same gate/API. Tried only if the main host yields
                // no intercepted stream.
                "Vidbolt" -> listOf(url.replace("vidbolt.xyz", "vidbolt.st"))
                "VidGold" -> listOf(
                    url.replace("player.vidgold.net", "player.vidmario.net"),
                    url.replace("player.vidgold.net", "player.vidqueen.st")
                )
                else -> emptyList()
            }
            label to (listOf(url) + alternates)
        }
    }

    // Last Primary route: load the watch page itself in a mobile-UA
    // WebView (Server 1 is hidden on mobile but present), click through
    // the picker/play controls, intercept the worker/CDN stream, and
    // verify it with playback headers before emitting.
    private suspend fun loadPrimaryWebView(
        watch: WatchContext,
        callback: (ExtractorLink) -> Unit
    ): Boolean = try {
        withTimeoutOrNull(18_000L) {
            loadWebViewServer(
                label = "Primary",
                embedUrls = listOf(watch.watchUrl),
                referer = "$mainUrl/",
                callback = callback,
                // Mobile UA: Server 1 is hidden but present, and a
                // programmatic click loads it with no extension gate.
                userAgent = null,
                script = PRIMARY_CLICK_SCRIPT,
                timeoutMs = 25_000L
            )
        } ?: false
    } catch (e: Exception) {
        false
    }

    private suspend fun loadWebViewServer(
        label: String,
        embedUrls: List<String>,
        referer: String,
        callback: (ExtractorLink) -> Unit,
        userAgent: String? = null,
        script: String = PLAY_CLICK_SCRIPT,
        timeoutMs: Long = 18_000L
    ): Boolean {
        for (embedUrl in embedUrls) {
            val resolver = WebViewResolver(
                interceptUrl = STREAM_URL_REGEX,
                additionalUrls = listOf(STREAM_URL_REGEX),
                // Real WebView UA by default: setting a desktop UA
                // breaks Cloudflare/Turnstile checks in embed players.
                // The Primary watch page is the one exception (its
                // Server 1 is desktop-only).
                userAgent = userAgent,
                useOkhttp = false,
                script = script,
                timeout = timeoutMs
            )
            val (fixed, extra) = try {
                resolver.resolveUsingWebView(embedUrl, referer)
            } catch (e: Exception) {
                null to emptyList()
            }
            val requests = (listOfNotNull(fixed) + extra)
                .distinctBy { it.url.toString() }
            var found = false
            val emitted = mutableSetOf<String>()
            for (request in requests.take(6)) {
                val url = request.url.toString()
                if (!isStreamUrl(url)) continue
                val captured = request.headers.names().associateWith { headerName ->
                    request.headers[headerName].orEmpty()
                }
                val playbackHeaders = playbackHeaders(captured, embedUrl)
                val linkReferer = playbackHeaders["Referer"] ?: "$mainUrl/"
                if (url.contains(".m3u8") || url.contains("/range/")) {
                    val verified = try {
                        verifiedVariantHeights(url, linkReferer, playbackHeaders)
                    } catch (e: Exception) {
                        null
                    } ?: continue
                    val heights = verified.heights
                    val language = bestLanguage(verified.languages)
                    if (languageRank(language) > 3) continue
                    val linkHeights = heights.ifEmpty { listOf(qualityFromUrl(url)) }
                    for (height in linkHeights.sortedDescending()) {
                        if (!emitted.add("$url:$height")) continue
                        callback(
                            serverLink(
                                url, label, height,
                                if (height == 0) "Auto" else "${height}p",
                                linkReferer, language,
                                ExtractorLinkType.M3U8, playbackHeaders
                            )
                        )
                        found = true
                    }
                } else {
                    if (!verifyVideoUrl(url, playbackHeaders)) continue
                    val quality = qualityFromUrl(url)
                    if (!emitted.add("$url:$quality")) continue
                    callback(
                        serverLink(
                            url, label, quality,
                            if (quality == 0) "Auto" else "${quality}p",
                            linkReferer, null,
                            if (url.contains(".mpd")) ExtractorLinkType.DASH
                            else ExtractorLinkType.VIDEO,
                            playbackHeaders
                        )
                    )
                    found = true
                }
            }
            if (found) return true
        }
        return false
    }

    // Headers playback will actually send: captured request headers,
    // minus hop-by-hop ones, with the User-Agent replaced by the
    // player's forced desktop UA. Verification uses this exact map,
    // so a verified link is verified the way it will be played.
    private fun playbackHeaders(
        captured: Map<String, String>,
        embedUrl: String
    ): Map<String, String> {
        val drop = setOf(
            "host", "connection", "accept-encoding", "range",
            "content-length", "upgrade-insecure-requests"
        )
        val out = LinkedHashMap<String, String>()
        for ((key, value) in captured) {
            if (key.lowercase() in drop) continue
            if (key.equals("User-Agent", ignoreCase = true)) continue
            out[key] = value
        }
        out["User-Agent"] = USER_AGENT
        if (out.keys.none { it.equals("Referer", ignoreCase = true) }) {
            out["Referer"] = embedUrl.substringBefore("?").let {
                it.substring(0, it.indexOf('/', 8) + 1)
            }
        }
        return out
    }

    private fun isStreamUrl(url: String): Boolean {
        val lower = url.lowercase()
        // HDPlay masters hide under /range/<token>.jpg (real HLS).
        if (lower.contains("/range/")) return true
        if (lower.contains(".ts") || lower.contains(".m4s") ||
            lower.contains(".vtt") || lower.contains(".srt") ||
            lower.contains(".jpg") || lower.contains(".png") ||
            lower.contains("subtitle") || lower.contains("analytics")
        ) {
            return false
        }
        return lower.contains(".m3u8") || lower.contains(".mpd") ||
            lower.contains(".mp4") || lower.contains(".mkv") ||
            lower.contains(".webm") || lower.contains("videoplayback") ||
            lower.contains("/manifest") || lower.contains("playlist")
    }

    private fun qualityFromUrl(url: String): Int {
        val match = Regex("""(2160|1440|1080|720|480|360)p|/(2160|1440|1080|720|480|360)/""")
            .find(url.lowercase()) ?: return 0
        return (match.groupValues[1].ifBlank { match.groupValues[2] }).toIntOrNull() ?: 0
    }

    // "CastleTV [Hindi] | 1080p" -> ("CastleTV", "Hindi");
    // "OneTouchTV | loklok" -> ("OneTouchTV", null).
    private fun serverLabel(stream: PlayApiStreamDto): Pair<String, String?> {
        val rawName = stream.name?.trim().orEmpty()
        val base = rawName.substringBefore("[").substringBefore("|").trim()
            .ifBlank { stream.provider?.trim().orEmpty() }
            .ifBlank { "PlayAPI" }
        val language = Regex("""\[([^\]]+)]""").find(rawName)?.groupValues?.get(1)
        return base to normalizeLanguage(language)
    }

    private suspend fun serverLink(
        url: String,
        server: String,
        quality: Int,
        label: String,
        referer: String,
        language: String?
    ): ExtractorLink = serverLink(
        url, server, quality, label, referer, language,
        ExtractorLinkType.M3U8, headers + ("Referer" to referer)
    )

    // Name carries exactly ONE language word, first: the app derives
    // audio language from the link name and its Hindi-first priority
    // only works when "Hindi" is present and no other language word
    // (checked earlier in its table, e.g. English) appears.
    // "Hindi · CastleTV · 1080p", "Moonflix · Unknown language · 720p".
    private suspend fun serverLink(
        url: String,
        server: String,
        quality: Int,
        label: String,
        referer: String,
        language: String?,
        type: ExtractorLinkType,
        linkHeaders: Map<String, String>
    ): ExtractorLink {
        val link = newExtractorLink(
            source = name,
            name = if (language != null) {
                "$language · $server · $label"
            } else {
                "$server · Unknown language · $label"
            },
            url = url,
            type = type
        ) {
            this.referer = referer
            this.quality = quality
            this.headers = linkHeaders
        }
        synchronized(linkMeta) {
            linkMeta[link] = LinkMeta(server, language, quality)
        }
        return link
    }

    // Returns the variant heights of a master playlist whose first
    // segment is real playable media (MPEG-TS or fMP4), an empty list
    // for a playable playlist without RESOLUTION tags, or null when the
    // source is dead (expired signature, PNG-wrapped segments, ...).
    private suspend fun verifiedVariantHeights(
        masterUrl: String,
        referer: String,
        requestHeaders: Map<String, String> = headers
    ): VerifiedMaster? {
        val master = fetchPlaylist(masterUrl, referer, requestHeaders) ?: return null
        val languages = audioLanguagesFromMaster(master)
        val variants = parseVariants(master, masterUrl)
        if (variants.isEmpty()) {
            // Media playlist served directly (no variants): playable if
            // its first segment is real media.
            val firstLine = master.lineSequence()
                .map { it.trim() }
                .firstOrNull { it.isNotEmpty() && !it.startsWith("#") }
                ?: return null
            return if (firstSegmentPlayable(
                    resolveUrl(masterUrl, firstLine), 0, referer, requestHeaders
                )
            ) VerifiedMaster(emptyList(), languages) else null
        }
        if (variants.none { it.second.contains(".m3u8") }) {
            return if (variants.take(3).any {
                    firstSegmentPlayable(it.second, 0, referer, requestHeaders)
                }
            ) VerifiedMaster(emptyList(), languages) else null
        }
        val heights = variants.mapNotNull { it.first }.distinct()
        val sorted = variants.sortedByDescending { it.first ?: 0 }
        val toCheck = listOfNotNull(sorted.firstOrNull(), sorted.lastOrNull()).distinct()
        var anyPlayable = false
        for ((_, variantUrl) in toCheck) {
            if (!variantUrl.contains(".m3u8")) {
                if (firstSegmentPlayable(variantUrl, 0, referer, requestHeaders)) anyPlayable = true
                continue
            }
            val variantText = fetchPlaylist(variantUrl, referer, requestHeaders) ?: continue
            val firstLine = variantText.lineSequence()
                .map { it.trim() }
                .firstOrNull { it.isNotEmpty() && !it.startsWith("#") }
                ?: continue
            if (firstSegmentPlayable(resolveUrl(variantUrl, firstLine), 0, referer, requestHeaders)) {
                anyPlayable = true
            }
        }
        return if (anyPlayable) VerifiedMaster(heights, languages) else null
    }

    private suspend fun fetchPlaylist(
        url: String,
        referer: String,
        requestHeaders: Map<String, String> = headers
    ): String? = try {
        val response = app.get(
            url,
            headers = if (referer.isBlank()) requestHeaders else requestHeaders + ("Referer" to referer),
            timeout = 6
        )
        val contentLength = response.headers["Content-Length"]?.toLongOrNull() ?: -1L
        if (contentLength > 3_000_000L) {
            null
        } else {
            val text = response.text
            if (text.contains("#EXTM3U")) text else null
        }
    } catch (e: Exception) {
        null
    }

    // First-segment byte check: MPEG-TS sync byte or fMP4 box. A PNG
    // header means obfuscated segments ExoPlayer cannot play. Nested
    // playlists (vidbolt style, no .m3u8 in the path) are followed one
    // level. A check that itself fails (network) does not block the link.
    private suspend fun firstSegmentPlayable(
        url: String,
        depth: Int,
        referer: String,
        requestHeaders: Map<String, String> = headers
    ): Boolean {
        val head = try {
            val response = app.get(
                url,
                headers = requestHeaders +
                    (if (referer.isBlank()) emptyMap() else mapOf("Referer" to referer)) +
                    ("Range" to "bytes=0-4095"),
                timeout = 10
            )
            // Range ignored + huge body: do not read it into memory;
            // a large non-HTML body is a real segment.
            val contentLength = response.headers["Content-Length"]
                ?.toLongOrNull() ?: -1L
            if (response.code == 200 && contentLength > 1_000_000L &&
                !response.headers["Content-Type"].orEmpty()
                    .contains("text/html", ignoreCase = true)
            ) {
                return true
            }
            response.text
        } catch (e: Exception) {
            return true
        }
        if (head.isEmpty()) return false
        if (head.contains("#EXTM3U")) {
            if (depth >= 2) return false
            val playlist = fetchPlaylist(url, referer, requestHeaders) ?: return false
            val segLine = playlist.lineSequence()
                .map { it.trim() }
                .firstOrNull { it.isNotEmpty() && !it.startsWith("#") }
                ?: return false
            return firstSegmentPlayable(resolveUrl(url, segLine), depth + 1, referer, requestHeaders)
        }
        if (head.startsWith("G")) return true
        val prefix = head.take(64)
        return prefix.contains("styp") || prefix.contains("ftyp") ||
            prefix.contains("moof")
    }

    private fun parseVariants(
        playlist: String,
        baseUrl: String
    ): List<Pair<Int?, String>> {
        val variants = mutableListOf<Pair<Int?, String>>()
        var pendingHeight: Int? = null
        for (rawLine in playlist.lineSequence()) {
            val line = rawLine.trim()
            if (line.startsWith("#EXT-X-STREAM-INF")) {
                pendingHeight = Regex("""RESOLUTION=\d+x(\d+)""")
                    .find(line)?.groupValues?.get(1)?.toIntOrNull()
            } else if (line.isNotEmpty() && !line.startsWith("#")) {
                variants.add(pendingHeight to resolveUrl(baseUrl, line))
                pendingHeight = null
            }
        }
        return variants
    }

    private fun resolveUrl(base: String, relative: String): String = try {
        java.net.URI(base).resolve(relative).toString()
    } catch (e: Exception) {
        relative
    }

    private fun ItemDto.toSearchResponse(): SearchResponse? {
        val itemId = tmdbId?.takeIf { it > 0 } ?: return null
        val itemTitle = title?.takeIf { it.isNotBlank() } ?: return null
        val itemType = if (type == "tv") "tv" else "movie"
        val url = "$mainUrl/title/$itemType/$itemId"
        val poster = poster?.upgradePoster()
        val itemYear = year?.toIntOrNull()
        val itemScore = rating?.takeIf { it > 0 }?.let { Score.from10(it) }
        return if (itemType == "tv") {
            newTvSeriesSearchResponse(itemTitle, url, TvType.TvSeries) {
                posterUrl = poster
                year = itemYear
                score = itemScore
            }
        } else {
            newMovieSearchResponse(itemTitle, url, TvType.Movie) {
                posterUrl = poster
                year = itemYear
                score = itemScore
            }
        }
    }

    private fun EpisodeDto.toEpisode(id: String, seasonNumber: Int): Episode {
        val episodeNumber = episode ?: 1
        val episodeRating = rating
        return newEpisode("tv:$id:$seasonNumber:$episodeNumber", initializer = {
            this.name = this@toEpisode.name
            this.season = seasonNumber
            this.episode = episodeNumber
            this.posterUrl = still
            this.description = overview
            this.score = episodeRating?.takeIf { it > 0 }?.let { Score.from10(it) }
            this.runTime = runtime?.times(60)
            addDate(airDate)
        }, fix = false)
    }

    private fun String.upgradePoster(): String =
        replace("/w185/", "/w500/").replace("/w342/", "/w500/")

    data class ItemDto(
        @JsonProperty("tmdbId") val tmdbId: Int? = null,
        @JsonProperty("type") val type: String? = null,
        @JsonProperty("title") val title: String? = null,
        @JsonProperty("year") val year: String? = null,
        @JsonProperty("poster") val poster: String? = null,
        @JsonProperty("backdrop") val backdrop: String? = null,
        @JsonProperty("rating") val rating: Double? = null,
        @JsonProperty("overview") val overview: String? = null,
        @JsonProperty("variants") val variants: List<VariantDto>? = null,
        @JsonProperty("source") val source: String? = null
    )

    data class VariantDto(
        @JsonProperty("corner") val corner: String? = null,
        @JsonProperty("title") val title: String? = null
    )

    data class CatalogDto(
        @JsonProperty("audioLangs") val audioLangs: List<String>? = null
    )

    data class DiscoverResponse(
        @JsonProperty("ok") val ok: Boolean? = null,
        @JsonProperty("page") val page: Int? = null,
        @JsonProperty("totalPages") val totalPages: Int? = null,
        @JsonProperty("platform") val platform: String? = null,
        @JsonProperty("items") val items: List<ItemDto>? = null
    )

    data class SearchResponseDto(
        @JsonProperty("ok") val ok: Boolean? = null,
        @JsonProperty("page") val page: Int? = null,
        @JsonProperty("totalPages") val totalPages: Int? = null,
        @JsonProperty("items") val items: List<ItemDto>? = null
    )

    data class RailDto(
        @JsonProperty("title") val title: String? = null,
        @JsonProperty("items") val items: List<ItemDto>? = null
    )

    data class CuratedResponse(
        @JsonProperty("ok") val ok: Boolean? = null,
        @JsonProperty("rails") val rails: List<RailDto>? = null
    )

    data class GenreDto(
        @JsonProperty("id") val id: Int? = null,
        @JsonProperty("name") val name: String? = null
    )

    data class CastDto(
        @JsonProperty("name") val name: String? = null,
        @JsonProperty("character") val character: String? = null,
        @JsonProperty("photo") val photo: String? = null
    )

    data class CertificationDto(
        @JsonProperty("rating") val rating: String? = null
    )

    data class SeasonDto(
        @JsonProperty("season_number") val seasonNumber: Int? = null,
        @JsonProperty("episode_count") val episodeCount: Int? = null,
        @JsonProperty("name") val name: String? = null
    )

    data class EpisodeDto(
        @JsonProperty("episode") val episode: Int? = null,
        @JsonProperty("name") val name: String? = null,
        @JsonProperty("overview") val overview: String? = null,
        @JsonProperty("airDate") val airDate: String? = null,
        @JsonProperty("runtime") val runtime: Int? = null,
        @JsonProperty("still") val still: String? = null,
        @JsonProperty("rating") val rating: Double? = null
    )

    data class TitleResponse(
        @JsonProperty("title") val title: String? = null,
        @JsonProperty("overview") val overview: String? = null,
        @JsonProperty("poster") val poster: String? = null,
        @JsonProperty("backdrop") val backdrop: String? = null,
        @JsonProperty("year") val year: String? = null,
        @JsonProperty("rating") val rating: Double? = null,
        @JsonProperty("certification") val certification: CertificationDto? = null,
        @JsonProperty("runtime") val runtime: Int? = null,
        @JsonProperty("genres") val genres: List<GenreDto>? = null,
        @JsonProperty("cast") val cast: List<CastDto>? = null,
        @JsonProperty("seasons") val seasons: List<SeasonDto>? = null,
        @JsonProperty("initialSeason") val initialSeason: Int? = null,
        @JsonProperty("initialEpisodes") val initialEpisodes: List<EpisodeDto>? = null,
        @JsonProperty("recommendations") val recommendations: List<ItemDto>? = null,
        @JsonProperty("originalLanguage") val originalLanguage: String? = null,
        @JsonProperty("catalog") val catalog: CatalogDto? = null
    )

    data class SeasonResponse(
        @JsonProperty("episodes") val episodes: List<EpisodeDto>? = null
    )

    data class MoonflixSourceDto(
        @JsonProperty("url") val url: String? = null,
        @JsonProperty("quality") val quality: String? = null
    )

    data class MoonflixResponse(
        @JsonProperty("available") val available: Boolean? = null,
        @JsonProperty("sources") val sources: List<MoonflixSourceDto>? = null,
        @JsonProperty("m3u8_path") val m3u8Path: String? = null,
        @JsonProperty("_base") val base: String? = null
    )

    data class PlayApiStreamDto(
        @JsonProperty("name") val name: String? = null,
        @JsonProperty("url") val url: String? = null,
        @JsonProperty("quality") val quality: String? = null,
        @JsonProperty("provider") val provider: String? = null
    )

    data class PlayApiResponse(
        @JsonProperty("streams") val streams: List<PlayApiStreamDto>? = null
    )

    data class EmbedStreamDto(
        @JsonProperty("url") val url: String? = null,
        @JsonProperty("resolution") val resolution: Any? = null,
        @JsonProperty("size") val size: Long? = null
    )

    data class CaptionDto(
        @JsonProperty("lang") val lang: String? = null,
        @JsonProperty("name") val name: String? = null,
        @JsonProperty("url") val url: String? = null
    )

    data class EmbedResponse(
        @JsonProperty("ok") val ok: Boolean? = null,
        @JsonProperty("mode") val mode: String? = null,
        @JsonProperty("exp") val exp: Long? = null,
        @JsonProperty("sig") val sig: String? = null,
        @JsonProperty("m3u8") val m3u8: String? = null,
        @JsonProperty("streams") val streams: List<EmbedStreamDto>? = null,
        @JsonProperty("captions") val captions: List<CaptionDto>? = null
    )
}
