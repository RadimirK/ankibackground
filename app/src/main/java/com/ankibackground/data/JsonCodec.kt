package com.ankibackground.data

import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

object JsonCodec {
    private val json = Json { ignoreUnknownKeys = true }

    fun list(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            json.decodeFromString(ListSerializer(String.serializer()), raw)
        }.getOrDefault(emptyList())
    }

    fun encodeList(values: List<String>): String =
        json.encodeToString(ListSerializer(String.serializer()), values)
}
