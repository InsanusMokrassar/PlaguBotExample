package dev.inmo.plagubot.example.plugins.welcome

import dev.inmo.plagubot.example.plugins.welcome.db.WelcomeTable
import dev.inmo.plagubot.example.plugins.welcome.model.ChatSettings
import dev.inmo.plagubot.example.plugins.welcome.model.sendWelcome
import dev.inmo.plagubot.plugins.inline.buttons.InlineButtonsDrawer
import dev.inmo.plagubot.plugins.inline.buttons.utils.InlineButtonsKeys
import dev.inmo.plagubot.plugins.inline.buttons.utils.extractChatIdAndData
import dev.inmo.plagubot.plugins.inline.buttons.utils.inlineDataButton
import dev.inmo.tgbotapi.extensions.api.answers.answer
import dev.inmo.tgbotapi.extensions.api.edit.edit
import dev.inmo.tgbotapi.extensions.api.send.reply
import dev.inmo.tgbotapi.extensions.api.send.send
import dev.inmo.tgbotapi.extensions.behaviour_builder.BehaviourContext
import dev.inmo.tgbotapi.extensions.behaviour_builder.expectations.waitAnyContentMessage
import dev.inmo.tgbotapi.extensions.behaviour_builder.triggers_handling.onMessageDataCallbackQuery
import dev.inmo.tgbotapi.extensions.utils.chatMessageOrNull
import dev.inmo.tgbotapi.extensions.utils.extensions.sameChat
import dev.inmo.tgbotapi.extensions.utils.types.buttons.inlineKeyboard
import dev.inmo.tgbotapi.extensions.utils.withContentOrNull
import dev.inmo.tgbotapi.libraries.cache.admins.AdminsCacheAPI
import dev.inmo.tgbotapi.libraries.cache.admins.doIfAdmin
import dev.inmo.tgbotapi.types.IdChatIdentifier
import dev.inmo.tgbotapi.types.MessageId
import dev.inmo.tgbotapi.types.UserId
import dev.inmo.tgbotapi.types.message.content.TextContent
import dev.inmo.tgbotapi.utils.row
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import org.koin.core.Koin

/**
 * Lets administrators inspect, set and remove a group's welcome message in a private chat.
 *
 * @param backDrawer Parent menu to open when the administrator chooses Back.
 * @param welcomeTable Storage shared with the `/welcome` command.
 * @param recacheChatId Optional forwarding destination for [sendWelcome].
 */
internal class WelcomeInlineButtons(
    /** Supplies the callback ID for the Back button. */
    private val backDrawer: InlineButtonsDrawer,

    /** Holds the current message reference for each group. */
    private val welcomeTable: WelcomeTable,

    /** Used when sending the previous message after removal. */
    private val recacheChatId: IdChatIdentifier?
) : InlineButtonsDrawer {
    /** Callback data shared by the keyboard and its handler. */
    companion object {
        /** Prefix that distinguishes welcome actions from other settings callbacks. */
        private const val welcomePrefix = "welcome"

        /** Requests a copy of the current welcome message. */
        private const val getMessageData = "${welcomePrefix}_gm"

        /** Starts the prompt for a new message. */
        private const val setMessageData = "${welcomePrefix}_s"

        /** Requests removal of the saved message. */
        private const val unsetMessageData = "${welcomePrefix}_us"

        /** Only these actions trigger an administrator check in this menu. */
        private val welcomeData = arrayOf(
            getMessageData,
            setMessageData,
            unsetMessageData,
        )
    }

    /** Label shown in the parent settings menu. */
    override val name: String
        get() = "Welcome"

    /** Identifier used to open this menu from other drawers. */
    override val id: String
        get() = "welcome"

    /** Updates the private keyboard, showing the preview action only for a saved message. */
    override suspend fun BehaviourContext.drawInlineButtons(
        chatId: IdChatIdentifier,
        userId: UserId,
        messageId: MessageId,
        key: String?
    ) {
        edit(
            chatId = userId,
            messageId = messageId,
            replyMarkup = inlineKeyboard {
                val currentMessageInfo = welcomeTable.get(chatId = chatId)
                row {
                    inlineDataButton(
                        text = "Set new",
                        chatId = chatId,
                        data = setMessageData,
                    )
                    inlineDataButton(
                        text = "Unset",
                        chatId = chatId,
                        data = unsetMessageData,
                    )
                }
                if (currentMessageInfo != null) {
                    row {
                        inlineDataButton(
                            text = "Get message",
                            chatId = chatId,
                            data = getMessageData,
                        )
                    }
                }
                row {
                    inlineDataButton(
                        text = "Back",
                        chatId = chatId,
                        data = backDrawer.id,
                    )
                }
            },
        )
    }

    /**
     * Registers administrator-only callbacks. Setting a message waits for private content or `/cancel`.
     * Removing a message also attempts to send the previous welcome to its target chat.
     */
    override suspend fun BehaviourContext.setupReactions(koin: Koin) {
        val adminsCacheApi = koin.get<AdminsCacheAPI>()

        onMessageDataCallbackQuery {
            val (chatId, data) = extractChatIdAndData(data = it.data) ?: return@onMessageDataCallbackQuery

            if (data !in welcomeData) {
                return@onMessageDataCallbackQuery
            }

            adminsCacheApi.doIfAdmin(
                chatId = chatId,
                userId = it.user.id,
            ) {
                when (data) {
                    getMessageData -> {
                        welcomeTable.get(chatId = chatId)?.let { settings ->
                            reply(
                                to = it.message.chatMessageOrNull() ?: error(message = "Message is expected to be an accessible ChatMessage"),
                                fromChatId = settings.sourceChatId,
                                messageId = settings.sourceMessageId,
                            )
                        } ?: let { _ ->
                            reply(to = it.message.chatMessageOrNull() ?: error(message = "Message is expected to be an accessible ChatMessage")) {
                                +"Currently welcome message is not set"
                            }
                        }
                        answer(callbackQuery = it)
                    }
                    setMessageData -> {
                        answer(callbackQuery = it)

                        val sent = send(
                            chatId = it.user.id,
                            text = "Ok, send me new welcome message or /cancel",
                        )

                        val sentByUser = waitAnyContentMessage().filter {
                            it.sameChat(other = sent)
                        }.first()

                        sentByUser.withContentOrNull<TextContent>()?.let {
                            if (it.content.text == "/cancel") {
                                edit(
                                    message = sent,
                                    text = "Set request has been cancelled",
                                )
                                return@onMessageDataCallbackQuery
                            }
                        }

                        val success = welcomeTable.set(
                            chatSettings = ChatSettings(
                                targetChatId = chatId,
                                sourceChatId = sentByUser.chat.id,
                                sourceMessageId = sentByUser.messageId,
                            ),
                        )
                        drawInlineButtons(
                            chatId = chatId,
                            userId = it.user.id,
                            messageId = it.message.messageId,
                            key = InlineButtonsKeys.Settings,
                        )
                        edit(message = sent) {
                            if (success) {
                                +"Set request has been cancelled"
                            } else {
                                +"For some reason I am unable to "
                            }
                        }
                    }
                    unsetMessageData -> {
                        val deletedSettings = welcomeTable.unset(chatId = chatId)

                        reply(to = it.message.chatMessageOrNull() ?: error(message = "Message is expected to be an accessible ChatMessage")) {
                            if (deletedSettings != null) {
                                +"Set request has been cancelled"
                            } else {
                                +"For some reason I am unable to "
                            }
                        }

                        drawInlineButtons(
                            chatId = chatId,
                            userId = it.user.id,
                            messageId = it.message.messageId,
                            key = InlineButtonsKeys.Settings,
                        )

                        deletedSettings?.sendWelcome(
                            bot = this,
                            recacheChatId = recacheChatId,
                        )

                        answer(callbackQuery = it)
                    }
                }
                Unit
            }
        }
    }
}
