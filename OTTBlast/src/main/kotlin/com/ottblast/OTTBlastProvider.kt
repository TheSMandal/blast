package com.ottblast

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
import com.lagradost.cloudstream3.addDate
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.mainPageOf
import com.lagradost.cloudstream3.newEpisode
import com.lagradost.cloudstream3.newHomePageResponse
import com.lagradost.cloudstream3.newMovieLoadResponse
import com.lagradost.cloudstream3.newMovieSearchResponse
import com.lagradost.cloudstream3.newSearchResponseList
import com.lagradost.cloudstream3.newTvSeriesLoadResponse
import com.lagradost.cloudstream3.newTvSeriesSearchResponse
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.newExtractorLink
import java.net.URLEncoder

class OTTBlastProvider : MainAPI() {
    override var mainUrl = "https://net78.cc"
    override var name = "OTT BLAST"
    override var lang = "en"
    override val hasMainPage = true
    override val hasQuickSearch = true
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries)

    private val headers = mapOf(
        "User-Agent" to "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0 Mobile Safari/537.36",
        "Referer" to "$mainUrl/"
    )

    // Section data is the exact discover query for that section, so paging
    // (See All) always continues the same feed. Platform strings must match
    // the API exactly: a wrong platform silently returns unfiltered results.
    override val mainPage = mainPageOf(
        "trending" to "Trending",
        "type=movie&sort=release" to "Latest Release Movies",
        "type=tv&sort=release" to "Latest Release Series",
        "platform=Netflix&type=movie&sort=popularity" to "Netflix Movies",
        "platform=Netflix&type=tv&sort=popularity" to "Netflix Series",
        "platform=PrimeVideo&type=movie&sort=popularity" to "Prime Video Movies",
        "platform=PrimeVideo&type=tv&sort=popularity" to "Prime Video Series",
        "platform=JioHotstar&type=movie&sort=popularity" to "JioHotstar Movies",
        "platform=JioHotstar&type=tv&sort=popularity" to "JioHotstar Series",
        "platform=SonyLIV&type=movie&sort=popularity" to "SonyLIV Movies",
        "platform=SonyLIV&type=tv&sort=popularity" to "SonyLIV Series",
        "platform=Crunchyroll&type=tv&sort=popularity" to "Crunchyroll Series",
        "platform=Crunchyroll&type=movie&sort=popularity" to "Crunchyroll Movies",
        "platform=MX&type=movie&sort=popularity" to "MX Player Movies",
        "platform=MX&type=tv&sort=popularity" to "MX Player Series",
        "type=movie&genre=10751&sort=popularity" to "Kids Movies",
        "type=tv&genre=10751&sort=popularity" to "Kids Series"
    )

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        if (request.data == "trending") {
            if (page > 1) return newHomePageResponse(emptyList(), false)
            val curated = app.get(
                "$mainUrl/api/catalog/curated/trending",
                headers = headers
            ).parsed<CuratedResponse>()
            val lists = curated.rails.orEmpty().mapNotNull { rail ->
                val items = rail.items.orEmpty().mapNotNull { it.toSearchResponse() }
                if (items.isEmpty()) null
                else HomePageList(rail.title ?: "Trending", items)
            }
            return newHomePageResponse(lists, false)
        }

        val discover = app.get(
            "$mainUrl/api/catalog/discover?${request.data}&page=$page",
            headers = headers
        ).parsed<DiscoverResponse>()

        // Guard against the API silently ignoring an unknown platform:
        // if a platform was requested, the response must echo it back.
        val requestedPlatform = Regex("platform=([^&]+)").find(request.data)?.groupValues?.get(1)
        if (requestedPlatform != null && discover.platform != requestedPlatform) {
            return newHomePageResponse(request, emptyList(), false)
        }

        val items = discover.items.orEmpty().mapNotNull { it.toSearchResponse() }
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
        val items = response.items.orEmpty().mapNotNull { it.toSearchResponse() }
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

    // Moonflix is the ONLY server (Samim's order 2026-12-21): no other
    // server is searched or emitted, so loading is a single API call
    // plus a quick reachability check of each returned source.
    //
    // Why the check: the Moonflix API serves cached sources whose signed
    // URLs are often already expired (measured 2026-12-21: vidbolt
    // "invalid or expired" 401, hakunaymatata CloudFront 403, PNG-wrapped
    // segments ExoPlayer cannot play). Emitting those showed broken
    // links on the phone, including "Moonflix 400p" — the old code put
    // Qualities.Unknown.value (400) in the link name for "Auto" sources.
    // Now every emitted link is a master playlist verified reachable
    // with a playable first segment, labelled with its real variant
    // heights (480p/720p/1080p...) so every quality can be chosen. The
    // master URL is emitted once per height: the app caps adaptive
    // selection at the picked link's height, and the master's separate
    // audio renditions (Hindi/English/...) stay intact.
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
        return loadMoonflixLinks(type, id, season, episode, callback)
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
            val heights = verifiedVariantHeights(url) ?: continue
            val apiQuality = when {
                source.quality.equals("4K", ignoreCase = true) -> 2160
                else -> source.quality?.filter { it.isDigit() }?.toIntOrNull()
            }
            val linkHeights = heights.ifEmpty { listOfNotNull(apiQuality) }
            if (linkHeights.isEmpty()) {
                // Playable master without RESOLUTION tags and an "Auto"
                // API label: emit once as Auto, never as a fake height.
                if (emittedHeights.add(0)) {
                    callback(moonflixLink(url, 0, "Auto"))
                    found = true
                }
                continue
            }
            for (height in linkHeights.sortedDescending()) {
                if (!emittedHeights.add(height)) continue
                callback(moonflixLink(url, height, "${height}p"))
                found = true
            }
        }
        return found
    }

    private suspend fun moonflixLink(url: String, quality: Int, label: String): ExtractorLink =
        newExtractorLink(
            source = name,
            name = "$name Moonflix $label",
            url = url,
            type = ExtractorLinkType.M3U8
        ) {
            this.referer = "https://embed.filmu.in/"
            this.quality = quality
            this.headers = headers + ("Referer" to "https://embed.filmu.in/")
        }

    // Returns the variant heights of a master playlist whose first
    // segment is real playable media (MPEG-TS or fMP4), an empty list
    // for a playable playlist without RESOLUTION tags, or null when the
    // source is dead (expired signature, PNG-wrapped segments, ...).
    private suspend fun verifiedVariantHeights(masterUrl: String): List<Int>? {
        val master = fetchPlaylist(masterUrl) ?: return null
        val variants = parseVariants(master, masterUrl)
        if (variants.isEmpty()) return null
        // Direct media playlist (segments, no variants).
        if (variants.none { it.second.contains(".m3u8") }) {
            return if (firstSegmentPlayable(variants.first().second, 0)) emptyList() else null
        }
        val heights = mutableListOf<Int>()
        var anyPlayable = false
        for ((height, variantUrl) in variants) {
            if (!variantUrl.contains(".m3u8")) {
                if (firstSegmentPlayable(variantUrl, 0)) {
                    anyPlayable = true
                    height?.let { heights.add(it) }
                }
                continue
            }
            val variantText = fetchPlaylist(variantUrl) ?: continue
            val firstLine = variantText.lineSequence()
                .map { it.trim() }
                .firstOrNull { it.isNotEmpty() && !it.startsWith("#") }
                ?: continue
            val playable = firstSegmentPlayable(resolveUrl(variantUrl, firstLine), 0)
            if (playable) {
                anyPlayable = true
                height?.let { heights.add(it) }
            }
        }
        return if (anyPlayable) heights.distinct() else null
    }

    private suspend fun fetchPlaylist(url: String): String? = try {
        val text = app.get(
            url,
            headers = headers + ("Referer" to "https://embed.filmu.in/"),
            timeout = 10
        ).text
        if (text.contains("#EXTM3U")) text else null
    } catch (e: Exception) {
        null
    }

    // First-segment byte check: MPEG-TS sync byte or fMP4 box. A PNG
    // header means obfuscated segments ExoPlayer cannot play. Nested
    // playlists (vidbolt style, no .m3u8 in the path) are followed one
    // level. A check that itself fails (network) does not block the link.
    private suspend fun firstSegmentPlayable(url: String, depth: Int): Boolean {
        val head = try {
            app.get(
                url,
                headers = headers + mapOf(
                    "Referer" to "https://embed.filmu.in/",
                    "Range" to "bytes=0-4095"
                ),
                timeout = 10
            ).text
        } catch (e: Exception) {
            return true
        }
        if (head.isEmpty()) return false
        if (head.contains("#EXTM3U")) {
            if (depth >= 2) return false
            val playlist = fetchPlaylist(url) ?: return false
            val segLine = playlist.lineSequence()
                .map { it.trim() }
                .firstOrNull { it.isNotEmpty() && !it.startsWith("#") }
                ?: return false
            return firstSegmentPlayable(resolveUrl(url, segLine), depth + 1)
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
        @JsonProperty("overview") val overview: String? = null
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
        @JsonProperty("recommendations") val recommendations: List<ItemDto>? = null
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


}
