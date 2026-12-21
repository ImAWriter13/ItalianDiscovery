package com.awe.discoveryplus

import com.fasterxml.jackson.databind.ObjectMapper
import com.lagradost.cloudstream3.ErrorLoadingException
import com.lagradost.cloudstream3.app
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.UUID

object DiscoveryApi {
    private const val BASE = "https://default.any-any.prd.api.discoveryplus.com"
    private val mapper = ObjectMapper()
    private val deviceId = UUID.randomUUID().toString()
    private var token: String? = null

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
        return baseHeaders() + ("Cookie" to "st=$t")
    }

    suspend fun cms(path: String, query: String = ""): Cms {
        val url = "$BASE/cms/$path?include=default&page[items.size]=50$query"
        var res = app.get(url, headers = headers())
        if (res.code == 401) {
            token = null
            res = app.get(url, headers = headers())
        }
        if (res.code != 200) throw ErrorLoadingException("discovery+: HTTP ${res.code} su $path")
        return Cms(mapper.readTree(res.text))
    }

    suspend fun playback(editId: String): Pair<String, String> {
        val session = UUID.randomUUID().toString()
        val body = mapper.writeValueAsString(
            mapOf(
                "appBundle" to "dplus",
                "applicationSessionId" to session,
                "playbackSessionId" to session,
                "consumptionType" to "streaming",
                "editId" to editId,
                "gdpr" to false,
                "firstPlay" to false,
                "playbackContext" to "watch",
                "features" to listOf("mlp"),
                "advertisingInfo" to mapOf("adBlockerDetection" to false),
                "userPreferences" to mapOf("videoQuality" to "best", "uiLanguage" to "it-IT"),
                "deviceInfo" to mapOf(
                    "deviceId" to deviceId, "make" to "desktop", "model" to "desktop",
                    "platform" to "WEB", "deviceType" to "web",
                    "os" to mapOf("name" to "Linux", "version" to "0.0.0"),
                    "browser" to mapOf("name" to "Firefox", "version" to "162.0"),
                    "player" to mapOf("sdk" to mapOf("name" to "Beam Player Desktop", "version" to "22.2.1")),
                ),
                "capabilities" to mapOf(
                    "manifests" to mapOf("formats" to mapOf("dash" to emptyMap<String, String>())),
                    "codecs" to mapOf(
                        "audio" to mapOf("decoders" to listOf(mapOf("codec" to "aac", "profiles" to listOf("lc", "he", "hev2")))),
                        "video" to mapOf(
                            "decoders" to listOf(mapOf("codec" to "h264", "maxLevel" to "4.2", "profiles" to listOf("high", "main", "baseline"))),
                            "hdrFormats" to emptyList<String>(),
                        ),
                    ),
                    "contentProtection" to mapOf("contentDecryptionModules" to listOf(mapOf("drmKeySystem" to "widevine"))),
                ),
            )
        )
        val res = app.post(
            "$BASE/any/playback/v1/playbackInfo",
            headers = headers(),
            requestBody = body.toRequestBody("application/json".toMediaTypeOrNull()),
        )
        val json = mapper.readTree(res.text)
        val manifest = json.path("manifest").path("url").asText("")
        val license = json.path("drm").path("schemes").path("widevine").path("licenseUrl").asText("")
        if (manifest.isBlank() || license.isBlank()) {
            throw ErrorLoadingException("(HTTP ${res.code}): subscription needed")
        }
        return manifest to license
    }
}
