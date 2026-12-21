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
import com.lagradost.cloudstream3.newSubtitleFile
import com.lagradost.cloudstream3.newTvSeriesLoadResponse
import com.lagradost.cloudstream3.newTvSeriesSearchResponse
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities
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

        var found = false

        // Moonflix (site server "Hindi · Multi-audio") first: its HLS
        // playlist and segment bytes are proven reachable from a
        // non-browser client, unlike the primary CDN route below.
        found = loadMoonflixLinks(type, id, season, episode, callback) || found
        found = loadPlayApiLinks(type, id, season, episode, callback) || found

        val watchUrl = buildString {
            append("$mainUrl/watch-tmdb/$id?type=$type")
            if (season != null) append("&se=$season")
            if (episode != null) append("&ep=$episode")
        }
        val html = try {
            app.get(watchUrl, headers = headers).text
        } catch (e: Exception) {
            return found
        }
        val et = Regex("""data-et="([^"]+)"""").find(html)?.groupValues?.get(1)
            ?: return found
        val px = Regex("""data-px="([^"]+)"""").find(html)?.groupValues?.get(1)
            ?.replace("&amp;", "&")
        val proxyBase = Regex("""data-proxy-base="([^"]+)"""").find(html)
            ?.groupValues?.get(1)?.replace("&amp;", "&")

        val embedUrl = buildString {
            append("$mainUrl/api/embed-tmdb/$id?type=$type")
            if (season != null) append("&se=$season")
            if (episode != null) append("&ep=$episode")
            append("&et=").append(URLEncoder.encode(et, "UTF-8"))
        }
        val embed = try {
            app.get(
                embedUrl,
                headers = headers + ("Referer" to watchUrl)
            ).parsed<EmbedResponse>()
        } catch (e: Exception) {
            return found
        }
        if (embed.ok != true) return found

        val streams = embed.streams.orEmpty()
            .filter { !it.url.isNullOrBlank() }
            .sortedByDescending { it.resolution ?: 0 }

        // Playback URL exactly as the site's own player builds it: when
        // data-proxy-base is an absolute worker URL, the stream goes
        // straight to that worker signed with the embed response exp/sig
        // (data-px is NOT a valid worker signature). Only a relative
        // proxy base uses data-px for hakunaymatata hosts.
        fun proxiedUrl(streamUrl: String): String? {
            val base = proxyBase?.takeIf { it.isNotBlank() } ?: "/api/proxy/video"
            val absolute = base.startsWith("http://") || base.startsWith("https://")
            val separator = if (absolute) "/?" else "?"
            val root = if (absolute) base.trimEnd('/') else "$mainUrl$base"
            val url = "$root$separator" + "url=" + URLEncoder.encode(streamUrl, "UTF-8")
            return when {
                !absolute && !px.isNullOrBlank() &&
                    streamUrl.contains("hakunaymatata.com", ignoreCase = true) -> url + px
                !embed.sig.isNullOrBlank() && embed.exp != null ->
                    url + "&exp=${embed.exp}&sig=" + URLEncoder.encode(embed.sig, "UTF-8")
                else -> null
            }
        }

        for (stream in streams) {
            val quality = stream.resolution ?: Qualities.Unknown.value
            val proxied = proxiedUrl(stream.url!!) ?: continue
            callback(
                newExtractorLink(
                    source = name,
                    name = "$name ${quality}p",
                    url = proxied,
                    type = ExtractorLinkType.VIDEO
                ) {
                    this.referer = "$mainUrl/"
                    this.quality = quality
                    this.headers = headers
                }
            )
            found = true
        }
        if (streams.isEmpty() && !embed.mp4.isNullOrBlank()) {
            val quality = embed.resolution?.toIntOrNull() ?: Qualities.Unknown.value
            val proxied = proxiedUrl(embed.mp4)
            if (proxied != null) {
                callback(
                    newExtractorLink(
                        source = name,
                        name = "$name ${quality}p",
                        url = proxied,
                        type = ExtractorLinkType.VIDEO
                    ) {
                        this.referer = "$mainUrl/"
                        this.quality = quality
                        this.headers = headers
                    }
                )
                found = true
            }
        }
        embed.m3u8?.takeIf { it.isNotBlank() }?.let { m3u8 ->
            callback(
                newExtractorLink(
                    source = name,
                    name = "$name HLS",
                    url = m3u8,
                    type = ExtractorLinkType.M3U8
                ) {
                    this.referer = "$mainUrl/"
                    this.headers = headers
                }
            )
            found = true
        }
        embed.dashUrl?.takeIf { it.isNotBlank() }?.let { dash ->
            callback(
                newExtractorLink(
                    source = name,
                    name = "$name DASH",
                    url = dash,
                    type = ExtractorLinkType.DASH
                ) {
                    this.referer = "$mainUrl/"
                    this.headers = headers
                }
            )
            found = true
        }
        // Direct signed MP4 last: the embed response itself reports
        // direct=false / mode=proxy, and the site only probes direct as a
        // fallback when the proxy route is rejected.
        for (stream in streams) {
            val quality = stream.resolution ?: Qualities.Unknown.value
            callback(
                newExtractorLink(
                    source = name,
                    name = "$name Direct ${quality}p",
                    url = stream.url!!,
                    type = ExtractorLinkType.VIDEO
                ) {
                    this.referer = "$mainUrl/"
                    this.quality = quality
                    this.headers = mapOf(
                        "User-Agent" to (headers["User-Agent"] ?: "")
                    )
                }
            )
            found = true
        }

        for (caption in embed.captions.orEmpty()) {
            val captionUrl = caption.url ?: continue
            val absolute = if (captionUrl.startsWith("http")) captionUrl
            else "$mainUrl$captionUrl"
            subtitleCallback(
                newSubtitleFile(caption.name ?: caption.lang ?: "Subtitle", absolute)
            )
        }
        return found
    }

    // PlayAPI (site server "Backup") stream API, as used by its own
    // player JS. Only CastleTV HLS streams are emitted: playlist and
    // segment bytes were proven reachable from a non-browser client with
    // the exact headers the app player sends. Other returned providers
    // were not proven (HubCloud drive pages, DahmerMovies 403,
    // StreamFlix closed, Vidlink info pages), so they are not emitted as
    // fake servers.
    // Worker API only. The main API endpoint was tried first in v3, but
    // its cold calls can hang for a very long time in this sequential
    // stage after Moonflix, which coincided with Moonflix playback
    // stopping on the test phone. Reverted to the v2 worker-only call so
    // Moonflix stays independent of that stage.
    private suspend fun loadPlayApiLinks(
        type: String,
        id: String,
        season: String?,
        episode: String?,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val apiType = if (type == "tv") "series" else "movie"
        val path = buildString {
            append("/api/streams/$apiType/$id")
            if (type == "tv") append("?season=${season ?: "1"}&episode=${episode ?: "1"}")
        }
        var found = false
        val seen = mutableSetOf<String>()
        for (base in listOf(
            "https://tmdb-embed-api.stayawayx.workers.dev"
        )) {
            if (found) break
            val response = try {
                app.get(base + path, headers = headers).parsed<PlayApiResponse>()
            } catch (e: Exception) {
                continue
            }
            if (response.success != true) continue
            for (stream in response.streams.orEmpty()) {
                if (stream.provider != "CastleTV") continue
                val url = stream.url?.takeIf { it.contains(".m3u8") } ?: continue
                if (!seen.add(url)) continue
                val quality = Regex("""/(\d{3,4})/[^/]*\.m3u8""").find(url)
                    ?.groupValues?.get(1)?.toIntOrNull()
                    ?: stream.quality?.filter { it.isDigit() }?.toIntOrNull()
                    ?: Qualities.Unknown.value
                val language = Regex("""\[(\w+)]""").find(stream.name.orEmpty())
                    ?.groupValues?.get(1)
                val label = listOfNotNull(
                    "$name PlayAPI CastleTV",
                    language,
                    if (quality > 0) "${quality}p" else null
                ).joinToString(" ")
                callback(
                    newExtractorLink(
                        source = name,
                        name = label,
                        url = url,
                        type = ExtractorLinkType.M3U8
                    ) {
                        this.referer = "$mainUrl/"
                        this.quality = quality
                        this.headers = headers
                    }
                )
                found = true
            }
        }
        return found
    }

    // Moonflix embed (player.moonflix.website) stream API, as used by its
    // own player JS: GET {api}/api/stream?tmdb={id}[&type=movie|&s=&e=]
    // returns HLS sources. Only the main API is used; the player's backup
    // API is suspended (HTTP 503), so it is not emitted.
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
        val response = try {
            app.get(
                apiUrl,
                headers = headers + mapOf(
                    "Referer" to "https://player.moonflix.website/",
                    "Origin" to "https://player.moonflix.website"
                )
            ).parsed<MoonflixResponse>()
        } catch (e: Exception) {
            return false
        }
        if (response.available == false) return false
        var found = false
        for (source in response.sources.orEmpty()) {
            val url = source.url?.takeIf { it.isNotBlank() } ?: continue
            val quality = source.quality
                ?.filter { it.isDigit() }?.toIntOrNull() ?: Qualities.Unknown.value
            callback(
                newExtractorLink(
                    source = name,
                    name = "$name Moonflix ${quality}p",
                    url = url,
                    type = ExtractorLinkType.M3U8
                ) {
                    this.referer = "https://embed.filmu.in/"
                    this.quality = quality
                    this.headers = headers + ("Referer" to "https://embed.filmu.in/")
                }
            )
            found = true
        }
        return found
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

    data class StreamDto(
        @JsonProperty("url") val url: String? = null,
        @JsonProperty("resolution") val resolution: Int? = null,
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
        @JsonProperty("mp4") val mp4: String? = null,
        @JsonProperty("m3u8") val m3u8: String? = null,
        @JsonProperty("dashUrl") val dashUrl: String? = null,
        @JsonProperty("resolution") val resolution: String? = null,
        @JsonProperty("streams") val streams: List<StreamDto>? = null,
        @JsonProperty("captions") val captions: List<CaptionDto>? = null,
        @JsonProperty("exp") val exp: Long? = null,
        @JsonProperty("sig") val sig: String? = null
    )

    data class MoonflixSourceDto(
        @JsonProperty("url") val url: String? = null,
        @JsonProperty("quality") val quality: String? = null
    )

    data class MoonflixResponse(
        @JsonProperty("available") val available: Boolean? = null,
        @JsonProperty("sources") val sources: List<MoonflixSourceDto>? = null
    )

    data class PlayApiStreamDto(
        @JsonProperty("name") val name: String? = null,
        @JsonProperty("url") val url: String? = null,
        @JsonProperty("quality") val quality: String? = null,
        @JsonProperty("provider") val provider: String? = null
    )

    data class PlayApiResponse(
        @JsonProperty("success") val success: Boolean? = null,
        @JsonProperty("streams") val streams: List<PlayApiStreamDto>? = null
    )
}
