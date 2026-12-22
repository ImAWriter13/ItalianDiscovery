package com.awe.discoveryplus

import com.fasterxml.jackson.databind.JsonNode
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.newDrmExtractorLink
import java.net.URLEncoder
import java.util.UUID

class DiscoveryPlusProvider : MainAPI() {
    override var mainUrl = "https://www.discoveryplus.com"
    override var name = "discovery+"
    override var lang = "it"
    override val hasMainPage = true
    override val supportedTypes = setOf(TvType.TvSeries, TvType.Movie, TvType.Live)

    private val widevine = UUID.fromString("edef8ba9-79d6-4ace-a3c8-27dcd51d21ed")

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val home = DiscoveryApi.cms("routes/home")
        val lists = mutableListOf<HomePageList>()

        val live = home.all("airing").mapNotNull { home.rel(it, "distributionChannel") }
            .distinctBy { it.path("id").asText() }
            .mapNotNull { channel ->
                val edit = home.rel(channel, "edit")?.path("id")?.asText() ?: return@mapNotNull null
                newLiveSearchResponse(channel.attr("name") ?: "Canale", "$mainUrl/live/$edit", TvType.Live) {
                    posterUrl = home.image(channel, "cover-artwork-horizontal", "default")
                }
            }
        if (live.isNotEmpty()) lists.add(HomePageList("In diretta", live, true))

        val rails = home.all("collection")
            .filter { it.attr("alias")?.startsWith("home-page") == true && it.attr("title") != null }
            .sortedByDescending { it.attr("alias")!!.contains("free") }
            .take(12)
        for (rail in rails) {
            var source = home
            var collection: JsonNode = rail
            if (home.items(rail).isEmpty()) {
                source = runCatching { DiscoveryApi.cms("collections/${rail.path("id").asText()}") }.getOrNull() ?: continue
                collection = source.root.path("data")
            }
            val results = source.items(collection).mapNotNull { toResult(source, it) }.distinctBy { it.url }
            if (results.isNotEmpty()) lists.add(HomePageList(rail.attr("title")!!, results))
        }
        return newHomePageResponse(lists, false)
    }

    private fun toResult(cms: Cms, item: JsonNode): SearchResponse? {
        val show = cms.rel(item, "show")
        val node = show ?: cms.rel(item, "video") ?: return null
        val route = cms.rel(node, "routes")?.attr("url") ?: return null
        val title = node.attr("name") ?: return null
        val poster = cms.image(node, "poster-with-logo", "default")
        return if (show != null) {
            newTvSeriesSearchResponse(title, "$mainUrl$route", TvType.TvSeries) { posterUrl = poster }
        } else {
            newMovieSearchResponse(title, "$mainUrl$route", TvType.Movie) { posterUrl = poster }
        }
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val q = URLEncoder.encode(query, "UTF-8")
        val cms = DiscoveryApi.cms("routes/search/result", "&contentFilter[query]=$q")
        val rail = cms.all("collection").firstOrNull { it.attr("alias") == "search-results-rail" }
            ?: return emptyList()
        return DiscoveryApi.allPages(rail.path("id").asText(), "&pf[query]=$q")
            .flatMap { page -> page.items(page.root.path("data")).mapNotNull { toResult(page, it) } }
            .distinctBy { it.url }
    }

    override suspend fun load(url: String): LoadResponse {
        val path = url.removePrefix(mainUrl).trim('/')
        val id = path.substringAfterLast('/')
        if (path.startsWith("live/")) {
            return newLiveStreamLoadResponse("Diretta", url, "$mainUrl/edit/$id")
        }
        val cms = DiscoveryApi.cms("routes/$path")

        if (path.startsWith("show/")) {
            val tabs = cms.all("collection").firstOrNull { it.attr("alias")?.contains("episodes") == true }
                ?: throw ErrorLoadingException("Nessun episodio trovato")
            val component = tabs.path("attributes").path("component")
            val showParam = component.path("mandatoryParams").asText()
            val showId = showParam.substringAfter("=")
            val show = cms.all("show").firstOrNull { it.path("id").asText() == showId }
                ?: throw ErrorLoadingException("Programma non trovato")

            val seasons = component.path("filters").flatMap { it.path("options") }.map { it.path("parameter").asText() }
            val episodes = mutableListOf<Episode>()
            for (season in seasons) {
                for (page in DiscoveryApi.allPages(tabs.path("id").asText(), "&$showParam&$season")) page.items(page.root.path("data")).mapNotNull { page.rel(it, "video") }.forEach { video ->
                    val edit = page.rel(video, "edit")?.path("id")?.asText() ?: return@forEach
                    episodes.add(newEpisode("$mainUrl/edit/$edit") {
                        name = video.attr("name")
                        this.season = video.attr("seasonNumber")?.toIntOrNull()
                        episode = video.attr("episodeNumber")?.toIntOrNull()
                        description = video.attr("description")
                        posterUrl = page.image(video, "default")
                    })
                }
            }
            return newTvSeriesLoadResponse(show.attr("name") ?: "discovery+", url, TvType.TvSeries, episodes) {
                posterUrl = cms.image(show, "poster-with-logo", "default")
                backgroundPosterUrl = cms.image(show, "default", "default-wide")
                plot = show.attr("longDescription")
            }
        }

        val player = cms.all("collection").firstOrNull { it.attr("alias")?.contains("rail-player") == true }
        val video = player?.let { cms.items(it) }?.firstNotNullOfOrNull { cms.rel(it, "video") }
            ?: cms.all("video").firstOrNull { it.path("id").asText() == id }
            ?: throw ErrorLoadingException("Video non trovato")
        val edit = cms.rel(video, "edit")?.path("id")?.asText() ?: throw ErrorLoadingException("Video non riproducibile")
        return newMovieLoadResponse(video.attr("name") ?: "discovery+", url, TvType.Movie, "$mainUrl/edit/$edit") {
            posterUrl = cms.image(video, "default")
            backgroundPosterUrl = cms.image(video, "default", "default-wide")
            plot = video.attr("longDescription")
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
    ): Boolean {
        val (manifest, license) = DiscoveryApi.playback(data.substringAfterLast('/'))
        callback(newDrmExtractorLink(name, name, manifest, ExtractorLinkType.DASH, widevine) {
            licenseUrl = license
            referer = "$mainUrl/"
        })
        return true
    }
}
