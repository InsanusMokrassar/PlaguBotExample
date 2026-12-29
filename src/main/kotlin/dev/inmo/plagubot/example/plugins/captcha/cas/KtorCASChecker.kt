package dev.inmo.plagubot.example.plugins.captcha.cas

import dev.inmo.tgbotapi.types.UserId
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.request.get
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Queries the CAS check endpoint for each lookup.
 *
 * @property httpClient Client used to send the Telegram user ID to CAS.
 * @property json Decoder for the CAS response.
 */
class KtorCASChecker(
    private val httpClient: HttpClient,
    private val json: Json
) : CASChecker {
    /**
     * The part of the CAS response used to decide whether to issue a challenge.
     *
     * @property ok True when CAS found a ban for the requested user.
     */
    @Serializable
    private data class CheckResponse(
        val ok: Boolean
    )

    /** Returns the CAS ban flag for [userId]. Request and decoding failures propagate to the caller. */
    override suspend fun isBanned(userId: UserId): Boolean = httpClient.get(
        urlString = "https://api.cas.chat/check?user_id=${userId.chatId}",
    ).body<String>().let {
        json.decodeFromString(
            deserializer = CheckResponse.serializer(),
            string = it,
        )
    }.ok
}
