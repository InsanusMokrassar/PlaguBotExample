package dev.inmo.plagubot.example.plugins.bans

import dev.inmo.micro_utils.coroutines.runCatchingLogging
import dev.inmo.micro_utils.repos.set
import dev.inmo.plagubot.example.plugins.bans.db.ChatsSettingsTable
import dev.inmo.plagubot.example.plugins.bans.models.ChatSettings
import dev.inmo.plagubot.example.plugins.bans.models.WorkMode
import dev.inmo.plagubot.plugins.inline.buttons.InlineButtonsDrawer
import dev.inmo.plagubot.plugins.inline.buttons.utils.InlineButtonsKeys
import dev.inmo.plagubot.plugins.inline.buttons.utils.drawerDataButton
import dev.inmo.plagubot.plugins.inline.buttons.utils.extractChatIdAndData
import dev.inmo.plagubot.plugins.inline.buttons.utils.inlineDataButton
import dev.inmo.tgbotapi.extensions.api.answers.answer
import dev.inmo.tgbotapi.extensions.api.edit.reply_markup.editMessageReplyMarkup
import dev.inmo.tgbotapi.extensions.api.edit.text.editMessageText
import dev.inmo.tgbotapi.extensions.api.send.reply
import dev.inmo.tgbotapi.extensions.api.send.sendMessage
import dev.inmo.tgbotapi.extensions.behaviour_builder.BehaviourContext
import dev.inmo.tgbotapi.extensions.behaviour_builder.expectations.waitText
import dev.inmo.tgbotapi.extensions.behaviour_builder.expectations.waitTextMessage
import dev.inmo.tgbotapi.extensions.behaviour_builder.oneOf
import dev.inmo.tgbotapi.extensions.behaviour_builder.parallel
import dev.inmo.tgbotapi.extensions.behaviour_builder.triggers_handling.onMessageDataCallbackQuery
import dev.inmo.tgbotapi.extensions.utils.chatMessageOrNull
import dev.inmo.tgbotapi.extensions.utils.types.buttons.inlineKeyboard
import dev.inmo.tgbotapi.libraries.cache.admins.AdminsCacheAPI
import dev.inmo.tgbotapi.requests.send.SendTextMessage
import dev.inmo.tgbotapi.types.IdChatIdentifier
import dev.inmo.tgbotapi.types.MessageId
import dev.inmo.tgbotapi.types.UserId
import dev.inmo.tgbotapi.types.message.textsources.BotCommandTextSource
import dev.inmo.tgbotapi.types.queries.callback.MessageDataCallbackQuery
import dev.inmo.tgbotapi.utils.botCommand
import dev.inmo.tgbotapi.utils.buildEntities
import dev.inmo.tgbotapi.utils.row
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import org.koin.core.Koin

/**
 * Lets administrators edit a group's warning and ban settings in a private chat.
 *
 * @property backDrawer Parent menu to open when the user presses Back.
 * @property adminsApi Verifies administrator access for the selected chat.
 * @property chatsSettings Stores settings for each chat or topic.
 */
internal class BansInlineButtonsDrawer(
    private val backDrawer: InlineButtonsDrawer,
    private val adminsApi: AdminsCacheAPI,
    private val chatsSettings: ChatsSettingsTable
) : InlineButtonsDrawer {
    /** Label shown in the parent settings menu. */
    override val name: String
        get() = "BanPlugin"

    /** Stable identifier used to route callbacks to this drawer. */
    override val id: String
        get() = "BanPlugin"

    /** Status symbol shown next to a toggle in the keyboard. */
    val Boolean.enabledSymbol
        get() = if (this) {
            "✅"
        } else {
            "❌"
        }

    /** Prefix that distinguishes moderation callbacks from other settings actions. */
    private val banDataPrefix = "ban_"

    /** Toggles whether members can request moderation. */
    private val toggleForUserData = "${banDataPrefix}userToggle"

    /** Toggles whether administrators can issue warnings and bans. */
    private val toggleForAdminData = "${banDataPrefix}adminToggle"

    /** Toggles whether administrators can receive warnings. */
    private val allowWarnAdminsData = "${banDataPrefix}allowWarnAdmins"

    /** Opens the prompt for a new warning threshold. */
    private val warnsCountData = "${banDataPrefix}warns"

    /**
     * Updates [messageId] in the private chat with [userId] to show settings for [chatId].
     * Users without administrator access receive an explanation.
     */
    override suspend fun BehaviourContext.drawInlineButtons(
        chatId: IdChatIdentifier,
        userId: UserId,
        messageId: MessageId,
        key: String?
    ) {
        val settings = chatsSettings.get(k = chatId) ?: ChatSettings()

        if (!adminsApi.isAdmin(
            chatId = chatId,
            userId = userId,
        )) {
            editMessageText(
                chatId = userId,
                messageId = messageId,
                text = "Ban settings are not supported for common users",
            )
            return
        }

        runCatchingLogging {
            editMessageReplyMarkup(
                chatId = userId,
                messageId = messageId,
                replyMarkup = inlineKeyboard {
                    row {
                        val forUsersEnabled = settings.workMode is WorkMode.EnabledForUsers
                        val usersEnabledSymbol = forUsersEnabled.enabledSymbol
                        inlineDataButton(
                            text = "$usersEnabledSymbol Users",
                            chatId = chatId,
                            data = toggleForUserData,
                        )
                        val forAdminsEnabled = settings.workMode is WorkMode.EnabledForAdmins
                        val adminsEnabledSymbol = forAdminsEnabled.enabledSymbol
                        inlineDataButton(
                            text = "$adminsEnabledSymbol Admins",
                            chatId = chatId,
                            data = toggleForAdminData,
                        )
                    }
                    row {
                        inlineDataButton(
                            text = "${settings.allowWarnAdmins.enabledSymbol} Warn admins",
                            chatId = chatId,
                            data = allowWarnAdminsData,
                        )
                    }
                    row {
                        inlineDataButton(
                            text = "Warns count: ${settings.warningsUntilBan}",
                            chatId = chatId,
                            data = warnsCountData,
                        )
                    }
                    row {
                        drawerDataButton(
                            drawer = backDrawer,
                            chatId = chatId,
                        )
                    }
                },
            )
        }
    }

    /**
     * Applies an administrator's setting change and refreshes the keyboard.
     * A threshold change waits for an integer or the cancel command.
     *
     * @return False for unrelated callbacks, unauthorized users or cancelled input.
     */
    internal suspend fun BehaviourContext.performMessageDataCallbackQuery(
        query: MessageDataCallbackQuery
    ): Boolean {
        val (chatId, data) = extractChatIdAndData(data = query.data)?.takeIf {
            it.second.startsWith(prefix = banDataPrefix)
        } ?: return false
        val userId = query.user.id

        if (!adminsApi.isAdmin(
            chatId = chatId,
            userId = userId,
        )) {
            return false
        }

        var needNewMessage = false

        val settings = chatsSettings.get(k = chatId) ?: ChatSettings()

        chatsSettings.set(
            chatId,
            settings.copy(
                workMode = when (data) {
                    toggleForUserData -> when (settings.workMode) {
                        WorkMode.Disabled -> WorkMode.EnabledForUsers
                        WorkMode.Enabled -> WorkMode.EnabledForAdmins
                        WorkMode.EnabledForAdmins -> WorkMode.Enabled
                        WorkMode.EnabledForUsers -> WorkMode.Disabled
                    }
                    toggleForAdminData -> when (settings.workMode) {
                        WorkMode.Disabled -> WorkMode.EnabledForAdmins
                        WorkMode.Enabled -> WorkMode.EnabledForUsers
                        WorkMode.EnabledForAdmins -> WorkMode.Disabled
                        WorkMode.EnabledForUsers -> WorkMode.Enabled
                    }
                    else -> settings.workMode
                },
                warningsUntilBan = when (data) {
                    warnsCountData -> {
                        needNewMessage = true
                        oneOf(
                            parallel {
                                waitTextMessage(
                                    initRequest = SendTextMessage(
                                        chatId = userId,
                                        entities = buildEntities {
                                            +"Type count of warns until ban or "
                                            botCommand(command = "cancel")
                                        },
                                    ),
                                ).filter { message ->
                                    (message.content.text.toIntOrNull() != null).also { passed ->
                                        if (!passed) {
                                            reply(
                                                to = message,
                                            ) {
                                                +"You should type some number instead or "
                                                botCommand(command = "cancel")
                                                +" instead of \""
                                                +message.content.textSources
                                                +"\""
                                            }
                                        }
                                    }
                                }.first().content.text.toIntOrNull()
                            },
                            parallel {
                                waitText().filter {
                                    it.textSources.any {
                                        it is BotCommandTextSource && it.command == "cancel"
                                    }
                                }.first()
                                sendMessage(
                                    chatId = userId,
                                    text = "Canceled",
                                )
                                null // if received command with cancel - just return null and next ?: will cancel everything
                            }
                        ) ?: return false
                    }
                    else -> settings.warningsUntilBan
                },
                allowWarnAdmins = when (data) {
                    allowWarnAdminsData -> {
                        !settings.allowWarnAdmins
                    }
                    else -> settings.allowWarnAdmins
                }
            )
        )

        if (needNewMessage) {
            reply(
                to = query.message.chatMessageOrNull() ?: error(message = "Message is expected to be an accessible ChatMessage"),
                text = "Updated",
            )
        }

        runCatchingLogging {
            drawInlineButtons(
                chatId = chatId,
                userId = query.user.id,
                messageId = query.message.messageId,
                key = InlineButtonsKeys.Settings,
            )
        }

        answer(callbackQuery = query)

        return true
    }

    /** Routes message callbacks to the settings handler and acknowledges handled queries. */
    override suspend fun BehaviourContext.setupReactions(koin: Koin) {
        onMessageDataCallbackQuery {
            if (performMessageDataCallbackQuery(query = it)) {
                answer(callbackQuery = it)
            }
        }
    }
}
