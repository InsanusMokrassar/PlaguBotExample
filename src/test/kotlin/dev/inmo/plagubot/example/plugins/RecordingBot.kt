package dev.inmo.plagubot.example.plugins

import dev.inmo.tgbotapi.bot.RequestsExecutor
import dev.inmo.tgbotapi.bot.exceptions.BotException
import dev.inmo.tgbotapi.requests.ForwardMessage
import dev.inmo.tgbotapi.requests.abstracts.Request
import dev.inmo.tgbotapi.requests.bot.GetMe
import dev.inmo.tgbotapi.requests.edit.text.EditChatMessageText
import dev.inmo.tgbotapi.requests.send.CopyMessage
import dev.inmo.tgbotapi.requests.send.SendDice
import dev.inmo.tgbotapi.requests.send.SendTextMessage
import dev.inmo.tgbotapi.types.ChatIdentifier
import dev.inmo.tgbotapi.types.IdChatIdentifier
import kotlinx.serialization.json.Json

/** Records outgoing Telegram calls and decodes local responses with each request's own serializer. */
internal class RecordingBot : RequestsExecutor {
    /** Calls in execution order, including failed attempts. */
    val requests = mutableListOf<Request<*>>()

    /** Fails a single copy request so a subsequent retry can succeed. */
    var nextCopyFailure: BotException? = null

    /** The last delivered message, used to attach callbacks to the exact chat and message. */
    lateinit var lastMessage: String
        private set

    /** Incoming updates use a different range of message IDs. */
    private var nextMessageId = 1000L

    /** Returns a Telegram message in the requested chat, preserving the ID on edits. */
    private fun message(
        chatId: ChatIdentifier?,
        content: String,
        id: Long = nextMessageId++,
    ): String {
        val recipient = (chatId as IdChatIdentifier).chatId.long
        val chat = if (recipient < 0) {
            """{"id":$recipient,"type":"group","title":"Group"}"""
        } else {
            """{"id":$recipient,"type":"private","first_name":"User"}"""
        }

        return """{"message_id":$id,"date":1700000000,"chat":$chat,
            "from":{"id":99,"first_name":"Bot","is_bot":true},$content}"""
    }

    /** Emulates the Bot API responses used by the plugin handlers without opening a connection. */
    override suspend fun <T : Any> execute(request: Request<T>): T {
        requests.add(element = request)
        val response = when (request) {
            GetMe -> """{"id":99,"first_name":"Bot","is_bot":true,"username":"example_bot"}"""
            is SendTextMessage -> message(
                chatId = request.chatId,
                content = """"text":${Json.encodeToString(value = request.text)}""",
            ).also {
                lastMessage = it
            }
            // Telegram roll 58 gives cherry, lemon and seven from left to right.
            is SendDice -> message(
                chatId = request.chatId,
                content = """"dice":{"emoji":"🎰","value":58}""",
            ).also {
                lastMessage = it
            }
            is EditChatMessageText -> message(
                chatId = request.chatId,
                content = """"text":${Json.encodeToString(value = request.text)}""",
                id = request.messageId.long,
            )
            is ForwardMessage -> message(
                chatId = request.toChatId,
                content = """"text":"Forwarded welcome"""",
            )
            is CopyMessage -> {
                nextCopyFailure?.let {
                    nextCopyFailure = null
                    throw it
                }
                """{"message_id":${nextMessageId++}}"""
            }
            else -> "true"
        }

        return Json.decodeFromString(
            deserializer = request.resultDeserializer,
            string = response,
        )
    }

    /** There is no HTTP client to close. */
    override fun close() = Unit
}
