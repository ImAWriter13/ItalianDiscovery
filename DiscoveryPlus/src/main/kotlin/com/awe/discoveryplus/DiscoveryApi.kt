package com.awe.discoveryplus

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ObjectNode
import com.lagradost.cloudstream3.ErrorLoadingException
import com.lagradost.cloudstream3.app
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.UUID

object DiscoveryApi {
    private const val BASE = "https://default.any-any.prd.api.discoveryplus.com"
    private val mapper = ObjectMapper()
    private const val PLAYBACK_TEMPLATE = """{"appBundle":"dplus","advertisingInfo":{"adBlockerDetection":false},"consumptionType":"streaming","deviceInfo":{"deviceId":"","browser":{"name":"Firefox","version":"162.0"},"make":"desktop","model":"desktop","os":{"name":"Linux","version":"0.0.0"},"platform":"WEB","deviceType":"web","player":{"sdk":{"name":"Beam Player Desktop","version":"22.2.1"},"mediaEngine":{"name":"GLUON_BROWSER","version":"12.1.0","labsConfigVersion":"playback_engine_gluon@web-1.3.0,playback_engine_gluon_disable_network_request_event@1.0.0,playback_engine_gluon_segment_download_during_drminit@1.0.0,playback_engine_gluon_abr_protocol_hybrid@1.0.0,playback_engine_gluon_initial_track_selection@1.0.0,playback_engine_gluon_disable_video_element_dom_check@1.0.0,playback_engine_gluon_cmcd@cmcd-1.0.0,"},"playerView":{"height":1200,"width":1920}}},"editId":"","capabilities":{"manifests":{"formats":{"dash":{}}},"codecs":{"audio":{"decoders":[{"codec":"aac","profiles":["lc","hev","hev2"]}]},"video":{"decoders":[{"codec":"h264","profiles":["high","main","baseline"],"maxLevel":"5.2","levelConstraints":{"width":{"min":0,"max":1920},"height":{"min":0,"max":630},"framerate":{"min":0,"max":60}}},{"codec":"h265","profiles":["main10","main"],"maxLevel":"5.2","levelConstraints":{"width":{"min":0,"max":1920},"height":{"min":0,"max":630},"framerate":{"min":0,"max":60}}},{"codec":"av1","profiles":["main"],"maxLevel":"5.2","levelConstraints":{"width":{"min":0,"max":1920},"height":{"min":0,"max":630},"framerate":{"min":0,"max":60}}},{"codec":"vp9","profiles":["profile0","profile2"],"maxLevel":"5.1","levelConstraints":{"width":{"min":0,"max":1920},"height":{"min":0,"max":630},"framerate":{"min":0,"max":60}}}],"hdrFormats":[]}},"contentProtection":{"contentDecryptionModules":[{"drmKeySystem":"clearkey"},{"drmKeySystem":"widevine","maxSecurityLevel":"l3"}]},"devicePlatform":{"memory":{"allocatedMemory":0,"freeAvailableMemory":1.7976931348623157e+308},"network":{"capabilities":{"protocols":{"http":{"byteRangeRequests":true}}},"lastKnownStatus":{"networkTransportType":"unknown"}},"videoSink":{"capabilities":{"colorGamuts":["standard"],"hdrFormats":[]},"lastKnownStatus":{"height":1200,"width":1920}}}},"gdpr":false,"firstPlay":false,"playbackSessionId":"","applicationSessionId":"","userPreferences":{"videoQuality":"best","uiLanguage":"it-IT"},"features":["mlp"],"playbackContext":"watch"}"""
    private val deviceId = UUID.randomUUID().toString()
    private var token: String? = null
    private var sessionState: String? = null

    private fun baseHeaders() = mapOf(
        "Origin" to "https://www.discoveryplus.com",
        "Referer" to "https://www.discoveryplus.com/",
        "x-disco-client" to "WEB:0.0.0:dplus:22.2.1",
        "x-disco-params" to "realm=bolt,bid=dplus,features=ar",
        "x-device-info" to "dplus/22.2.1 (desktop/desktop; Linux/0.0.0; $deviceId/$deviceId)",
        "x-wbd-preferred-language" to "it-IT",
        "x-wbd-time-zone" to "Europe/Rome",
    )

    private suspend fun headers(): Map<String, String> {
        val t = token ?: app.get("$BASE/token?realm=bolt", headers = baseHeaders()).let { res ->
            mapper.readTree(res.text).path("data").path("attributes").path("token").asText("")
                .ifBlank { throw ErrorLoadingException("discovery+: token non ottenuto (HTTP ${res.code})") }
        }.also { token = it }
        val auth = baseHeaders() + ("Cookie" to "st=$t")
        // Il sito fa il "bootstrap" della sessione e poi rimanda indietro questo header
        val state = sessionState ?: app.post(
            "$BASE/session-context/headwaiter/v1/bootstrap",
            headers = auth,
            requestBody = "{}".toRequestBody("application/json".toMediaTypeOrNull()),
        ).headers["x-wbd-session-state"]?.also { sessionState = it }
        return if (state == null) auth else auth + ("x-wbd-session-state" to state)
    }

    suspend fun cms(path: String, query: String = ""): Cms {
        val url = "$BASE/cms/$path?include=default&page[items.size]=50$query"
        var res = app.get(url, headers = headers())
        if (res.code == 401) {
            token = null
            sessionState = null
            res = app.get(url, headers = headers())
        }
        if (res.code != 200) throw ErrorLoadingException("discovery+: HTTP ${res.code} su $path")
        return Cms(mapper.readTree(res.text))
    }

    /** Tutte le pagine di una collezione: il server ne dà poche per volta. */
    suspend fun allPages(id: String, query: String): List<Cms> {
        val pages = mutableListOf<Cms>()
        var number = 1
        do {
            val page = cms("collections/$id", "$query&page[items.number]=$number")
            pages.add(page)
            val total = page.root.path("data").path("meta").path("itemsTotalPages").asInt(1)
            number++
        } while (number <= total && number <= 40)
        return pages
    }

    suspend fun playback(editId: String): Pair<String, String> {
        val session = UUID.randomUUID().toString()
        // Stessa richiesta del player web, cambiano solo gli identificativi
        val request = mapper.readTree(PLAYBACK_TEMPLATE) as ObjectNode
        request.put("editId", editId)
        request.put("playbackSessionId", session)
        request.put("applicationSessionId", session)
        (request.path("deviceInfo") as ObjectNode).put("deviceId", deviceId)
        val body = mapper.writeValueAsString(request)
        val res = app.post(
            "$BASE/any/playback/v1/playbackInfo",
            headers = headers(),
            requestBody = body.toRequestBody("application/json".toMediaTypeOrNull()),
        )
        val json = mapper.readTree(res.text)
        val manifest = json.path("manifest").path("url").asText("")
        val license = json.path("drm").path("schemes").path("widevine").path("licenseUrl").asText("")
        if (manifest.isBlank() || license.isBlank()) {
            throw ErrorLoadingException("(HTTP ${res.code}): subscription needed? playbackInfo: ${res.text.take(300)}")
        }
        return manifest to license
    }
}
