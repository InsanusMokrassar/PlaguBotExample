package dev.inmo.plagubot.example.plugins.bans.utils

import kotlinx.serialization.json.Json

/** Reads and writes stored chat settings and warning keys, tolerating extra JSON fields. */
internal val banPluginSerialFormat = Json {
    ignoreUnknownKeys = true
}
