package com.awe.discoveryplus

import com.fasterxml.jackson.databind.JsonNode

class Cms(val root: JsonNode) {
    private val index = root.path("included").associateBy { key(it.path("type").asText(), it.path("id").asText()) }

    private fun key(type: String, id: String) = "$type/$id"

    fun all(type: String) = root.path("included").filter { it.path("type").asText() == type }

    fun rel(node: JsonNode, name: String): JsonNode? {
        val ref = node.path("relationships").path(name).path("data")
        val one = if (ref.isArray) ref.firstOrNull() else ref.takeIf { it.isObject }
        return one?.let { index[key(it.path("type").asText(), it.path("id").asText())] }
    }

    fun items(collection: JsonNode) = collection.path("relationships").path("items").path("data")
        .mapNotNull { index[key("collectionItem", it.path("id").asText())] }

    fun image(node: JsonNode, vararg kinds: String): String? {
        val images = node.path("relationships").path("images").path("data")
            .mapNotNull { index[key("image", it.path("id").asText())]?.path("attributes") }
        val best = kinds.firstNotNullOfOrNull { k -> images.firstOrNull { it.path("kind").asText() == k } }
        return (best ?: images.firstOrNull())?.path("src")?.asText()
    }
}

fun JsonNode.attr(name: String): String? =
    path("attributes").path(name).asText("").ifBlank { null }
