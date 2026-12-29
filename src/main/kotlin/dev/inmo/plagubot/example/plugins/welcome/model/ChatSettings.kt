package dev.inmo.plagubot.example.plugins.welcome.model

import dev.inmo.micro_utils.coroutines.runCatchingLogging
import dev.inmo.tgbotapi.bot.TelegramBot
import dev.inmo.tgbotapi.bot.exceptions.RequestException
import dev.inmo.tgbotapi.extensions.api.forwardMessage
import dev.inmo.tgbotapi.extensions.api.send.copyMessage
import dev.inmo.tgbotapi.extensions.utils.accessibleMessageOrNull
import dev.inmo.tgbotapi.types.IdChatIdentifier
import dev.inmo.tgbotapi.types.MessageId
import dev.inmo.tgbotapi.types.ReplyParameters
import kotlinx.serialization.Serializable

/**
 * Links a destination chat to the Telegram message the bot copies when members join.
 *
 * @param targetChatId Group to welcome members in, including the topic when specified.
 * @param sourceChatId Chat where the administrator submitted the welcome message.
 * @param sourceMessageId Identifier of that message within [sourceChatId].
 */
@Serializable
internal data class ChatSettings(
    /** Default destination for [sendWelcome]. */
    val targetChatId: IdChatIdentifier,

    /** Source chat the bot must retain access to. */
    val sourceChatId: IdChatIdentifier,

    /** The original message must remain available for copying. */
    val sourceMessageId: MessageId
)

/**
 * Copies the saved message to [targetChatId]. If [replyTo] is unavailable, Telegram may send
 * the welcome without a reply. [recacheChatId] is the optional forwarding destination for retries.
 *
 * @return The new message ID, or null if copying failed and the failure was logged.
 */
internal suspend fun ChatSettings.sendWelcome(
    bot: TelegramBot,
    recacheChatId: IdChatIdentifier?,
    targetChatId: IdChatIdentifier = this.targetChatId,
    replyTo: MessageId? = null
): MessageId? {
    return runCatchingLogging {
        bot.copyMessage(
            fromChatId = sourceChatId,
            messageId = sourceMessageId,
            toChatId = targetChatId,
            replyParameters = replyTo?.let {
                ReplyParameters(
                    chatIdentifier = targetChatId,
                    messageId = it,
                    allowSendingWithoutReply = true,
                )
            },
        )
    }.onFailure {
        recacheChatId?.let {
            if (it is RequestException && it.plainAnswer.contains(other = "message to copy not found")) {
                return runCatchingLogging {
                    val forwarded = bot.forwardMessage(
                        fromChatId = sourceChatId,
                        messageId = sourceMessageId,
                        toChatId = recacheChatId,
                    )
                    bot.copyMessage(
                        toChatId = targetChatId,
                        message = forwarded.accessibleMessageOrNull() ?: error(message = "Message is expected to be accessible"),
                        replyParameters = replyTo?.let {
                            ReplyParameters(
                                chatIdentifier = targetChatId,
                                messageId = it,
                                allowSendingWithoutReply = true,
                            )
                        },
                    )
                }.getOrNull()
            }
        }
    }.getOrNull()
}
