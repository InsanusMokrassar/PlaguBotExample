package dev.inmo.plagubot.example.plugins.captcha.settings

import dev.inmo.micro_utils.coroutines.runCatchingLogging
import dev.inmo.micro_utils.repos.create
import dev.inmo.micro_utils.repos.exposed.initTable
import dev.inmo.micro_utils.repos.exposed.keyvalue.AbstractExposedKeyValueRepo
import dev.inmo.micro_utils.repos.set
import dev.inmo.micro_utils.repos.unset
import dev.inmo.plagubot.example.plugins.captcha.db.CaptchaChatsSettingsRepo
import dev.inmo.plagubot.example.plugins.captcha.provider.CaptchaProvider.ExpressionCaptchaProvider
import dev.inmo.plagubot.example.plugins.captcha.provider.CaptchaProvider.SimpleCaptchaProvider
import dev.inmo.plagubot.example.plugins.captcha.provider.CaptchaProvider.SlotMachineCaptchaProvider
import dev.inmo.plagubot.plugins.inline.buttons.InlineButtonsDrawer
import dev.inmo.plagubot.plugins.inline.buttons.utils.InlineButtonsKeys
import dev.inmo.plagubot.plugins.inline.buttons.utils.drawerDataButtonRow
import dev.inmo.plagubot.plugins.inline.buttons.utils.extractChatIdAndData
import dev.inmo.plagubot.plugins.inline.buttons.utils.inlineDataButton
import dev.inmo.tgbotapi.extensions.api.answers.answer
import dev.inmo.tgbotapi.extensions.api.delete
import dev.inmo.tgbotapi.extensions.api.edit.edit
import dev.inmo.tgbotapi.extensions.api.send.reply
import dev.inmo.tgbotapi.extensions.behaviour_builder.BehaviourContext
import dev.inmo.tgbotapi.extensions.behaviour_builder.expectations.waitTextMessage
import dev.inmo.tgbotapi.extensions.behaviour_builder.triggers_handling.onMessageDataCallbackQuery
import dev.inmo.tgbotapi.extensions.utils.chatIdOrNull
import dev.inmo.tgbotapi.extensions.utils.chatMessageOrNull
import dev.inmo.tgbotapi.extensions.utils.extensions.sameChat
import dev.inmo.tgbotapi.extensions.utils.ifChatId
import dev.inmo.tgbotapi.extensions.utils.types.buttons.dataButton
import dev.inmo.tgbotapi.extensions.utils.types.buttons.inlineKeyboard
import dev.inmo.tgbotapi.types.*
import dev.inmo.tgbotapi.types.buttons.InlineKeyboardButtons.CallbackDataInlineKeyboardButton
import dev.inmo.tgbotapi.types.buttons.InlineKeyboardMarkup
import dev.inmo.tgbotapi.types.queries.callback.MessageDataCallbackQuery
import dev.inmo.tgbotapi.utils.row
import korlibs.time.seconds
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.StringFormat
import kotlinx.serialization.builtins.PairSerializer
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.statements.UpdateBuilder
import org.jetbrains.exposed.v1.jdbc.Database
import org.koin.core.Koin

/**
 * Edits a group's captcha policy from a settings message in the user's chat.
 *
 * @property backDrawer Menu to reopen when the user leaves captcha settings.
 * @property chatsSettingsRepo Stores each group's captcha policy.
 * @param stringFormat Encodes the user and message IDs that identify a menu.
 * @param database Stores the chat associated with each open menu.
 */
class InlineSettings(
    private val backDrawer: InlineButtonsDrawer,
    private val chatsSettingsRepo: CaptchaChatsSettingsRepo,
    stringFormat: StringFormat,
    database: Database
) : InlineButtonsDrawer {
    /** Callback data shared by the keyboards and their handlers. */
    companion object {
        /** Namespace for captcha callbacks. */
        private const val captchaPrefix = "captcha"
        /** Prefix for actions that turn a setting on. */
        private const val captchaEnablePrefix = "${captchaPrefix}_e"
        /** Prefix for actions that turn a setting off. */
        private const val captchaDisablePrefix = "${captchaPrefix}_d"

        /** Start checking newcomers. */
        private const val enableData = captchaEnablePrefix
        /** Suspend checks and retain the configured provider. */
        private const val disableData = captchaDisablePrefix

        /** Delete messages announcing new members. */
        private const val enableAutoRemoveEventsData = "${captchaEnablePrefix}_rm_e"
        /** Keep messages announcing new members. */
        private const val disableAutoRemoveEventsData = "${captchaDisablePrefix}_rm_e"

        /** Delete processed captcha commands. */
        private const val enableAutoRemoveCommandsData = "${captchaEnablePrefix}_rm_c"
        /** Keep processed captcha commands. */
        private const val disableAutoRemoveCommandsData = "${captchaDisablePrefix}_rm_c"

        /** Ban members who fail verification. */
        private const val enableKickOnUnsuccessData = "${captchaEnablePrefix}_kick"
        /** Leave members restricted after a failed challenge. */
        private const val disableKickOnUnsuccessData = "${captchaDisablePrefix}_kick"

        /** Check for CAS bans before issuing challenges. */
        private const val enableCASData = "${captchaEnablePrefix}_cas"
        /** Skip the CAS ban check. */
        private const val disableCASData = "${captchaDisablePrefix}_cas"

        /** Verify applicants before approving join requests. */
        private const val enableReactOnJoinRequestData = "${captchaEnablePrefix}_react_join_requests"
        /** Verify members when they enter the group. */
        private const val disableReactOnJoinRequestData = "${captchaDisablePrefix}_react_join_requests"

        /** Accept previous passes of sufficient difficulty. */
        private const val enableAutoPassKnownData = "${captchaEnablePrefix}_auto_pass_known"
        /** Require a fresh challenge even after a previous pass. */
        private const val disableAutoPassKnownData = "${captchaDisablePrefix}_auto_pass_known"

        /** Namespace for provider selection and configuration. */
        private const val providersPrefix = "${captchaPrefix}_p"
        /** Open the provider menu. */
        private const val providerSettingsData = "${providersPrefix}_sp"
        /** Select the arithmetic challenge with default settings. */
        private const val useExpressionData = "${providerSettingsData}_e"
        /** Select the slot machine challenge with default settings. */
        private const val useSlotsData = "${providerSettingsData}_sl"
        /** Select the single-button challenge with default settings. */
        private const val useSimpleData = "${providerSettingsData}_s"

        /** Prompt for the active provider's time limit in seconds. */
        private const val providerCaptchaTimeData = "${providersPrefix}_ct"

        /** Prompt for the largest number allowed in an expression. */
        private const val expressionOperandMaxData = "${useExpressionData}_om"
        /** Prompt for the number of arithmetic operations. */
        private const val expressionOperationsData = "${useExpressionData}_o"
        /** Prompt for the number of answer buttons. */
        private const val expressionAnswersData = "${useExpressionData}_an"
        /** Prompt for the number of guesses per challenge. */
        private const val expressionAttemptsData = "${useExpressionData}_a"

        /** Marks enabled options and the selected provider. */
        private const val successfulSymbol = "✅"
        /** Marks disabled options. */
        private const val unsuccessfulSymbol = "❌"
    }

    /** Label displayed in the parent settings menu. */
    override val name: String
        get() = "Captcha"

    /** Identifies this menu in navigation callbacks. */
    override val id: String
        get() = "captcha"

    /**
     * Maps a user's settings message to the group and optional topic being configured.
     *
     * @param database Database holding the menu associations.
     * @property stringFormat Encodes and decodes each composite message key.
     */
    private class InternalRepo(
        database: Database,
        private val stringFormat: StringFormat
    ) : AbstractExposedKeyValueRepo<Pair<UserId, MessageId>, IdChatIdentifier>(
        database,
        "captcha_inline_settings_associations",
    ) {
        /** Message IDs are scoped to a chat, so the key also includes the user ID. */
        val pairSerializer = PairSerializer(
            keySerializer = UserId.serializer(),
            valueSerializer = MessageId.serializer(),
        )

        /** Serialized user and message IDs of the menu. */
        override val keyColumn = text(name = "messageInfo")
        /** Group whose settings the menu controls. */
        private val chatIdColumn = long(name = "chatId")
        /** Target topic, or null for the whole group. */
        private val threadIdColumn = long(name = "threadId").nullable().default(defaultValue = null)

        /** Locates the association for a specific menu message. */
        override val selectById: (Pair<UserId, MessageId>) -> Op<Boolean> = {
            keyColumn.eq(
                t = stringFormat.encodeToString(
                    serializer = pairSerializer,
                    value = it,
                ),
            )
        }

        /** Matches both the group and topic, including an absent topic. */
        override val selectByValue: (IdChatIdentifier) -> Op<Boolean> = {
            chatIdColumn.eq(t = it.chatId.long).and(
                op = it.threadId?.long?.let {
                    threadIdColumn.eq(t = it)
                } ?: threadIdColumn.isNull(),
            )
        }

        /** Reads the user and message IDs that identify the menu. */
        override val ResultRow.asKey: Pair<UserId, MessageId>
            get() = stringFormat.decodeFromString(
                deserializer = pairSerializer,
                string = get(expression = keyColumn),
            )

        /** Reconstructs the target group and optional topic from the row. */
        override val ResultRow.asObject: IdChatIdentifier
            get() = IdChatIdentifier(
                chatId = RawChatId(long = get(expression = chatIdColumn)),
                threadId = get(expression = threadIdColumn)?.let(block = ::MessageThreadId),
            )

        init {
            initTable()
        }

        /** Writes the target of the menu, clearing any previous topic when [v] has none. */
        override fun update(
            k: Pair<UserId, MessageId>,
            v: IdChatIdentifier,
            it: UpdateBuilder<Int>
        ) {
            it[chatIdColumn] = v.chatId.long
            it[threadIdColumn] = v.threadId?.long
        }

        /** Encodes [k] in the same format used by [selectById]. */
        override fun insertKey(
            k: Pair<UserId, MessageId>,
            v: IdChatIdentifier,
            it: UpdateBuilder<Int>,
        ) {
            it[keyColumn] = stringFormat.encodeToString(
                serializer = pairSerializer,
                value = k,
            )
        }
    }

    /** Resolves callbacks to the group configured by each menu message. */
    private val internalRepo = InternalRepo(
        database = database,
        stringFormat = stringFormat,
    )

    /**
     * Displays the policy for [chatId] on message [messageId] in the chat with [userId].
     * Records which group this message controls for subsequent callbacks.
     * When verification is disabled, only the enable and back buttons are available.
     */
    override suspend fun BehaviourContext.drawInlineButtons(
        chatId: IdChatIdentifier,
        userId: UserId,
        messageId: MessageId,
        key: String?
    ) {
        val chatSettings = chatsSettingsRepo.getById(id = chatId) ?: ChatSettings(chatId = chatId)
        edit(
            chatId = userId,
            messageId = messageId,
            replyMarkup = inlineKeyboard {
                if (chatSettings.enabled) {
                    row {
                        dataButton(
                            text = "${successfulSymbol}Enabled",
                            data = disableData,
                        )
                    }
                    row {
                        dataButton(
                            text = "${if (chatSettings.reactOnJoinRequest) successfulSymbol else unsuccessfulSymbol}Join requests mode",
                            data = if (chatSettings.reactOnJoinRequest) {
                                disableReactOnJoinRequestData
                            } else {
                                enableReactOnJoinRequestData
                            },
                        )
                    }
                    row {
                        dataButton(
                            text = "${if (chatSettings.autoPassKnown) successfulSymbol else unsuccessfulSymbol}Auto pass known users",
                            data = if (chatSettings.autoPassKnown) {
                                disableAutoPassKnownData
                            } else {
                                enableAutoPassKnownData
                            },
                        )
                    }
                    listOf(
                        CallbackDataInlineKeyboardButton(
                            text = "${if (chatSettings.autoRemoveEvents) successfulSymbol else unsuccessfulSymbol}Remove events",
                            callbackData = if (chatSettings.autoRemoveEvents) {
                                disableAutoRemoveEventsData
                            } else {
                                enableAutoRemoveEventsData
                            },
                        ),
                        CallbackDataInlineKeyboardButton(
                            text = "${if (chatSettings.autoRemoveCommands) successfulSymbol else unsuccessfulSymbol}Remove commands",
                            callbackData = if (chatSettings.autoRemoveCommands) {
                                disableAutoRemoveCommandsData
                            } else {
                                enableAutoRemoveCommandsData
                            },
                        ),
                        CallbackDataInlineKeyboardButton(
                            text = "${if (chatSettings.kickOnUnsuccess) successfulSymbol else unsuccessfulSymbol}Kick",
                            callbackData = if (chatSettings.kickOnUnsuccess) {
                                disableKickOnUnsuccessData
                            } else {
                                enableKickOnUnsuccessData
                            },
                        ),
                        CallbackDataInlineKeyboardButton(
                            text = "${if (chatSettings.casEnabled) successfulSymbol else unsuccessfulSymbol}CAS",
                            callbackData = if (chatSettings.casEnabled) {
                                disableCASData
                            } else {
                                enableCASData
                            },
                        ),
                        CallbackDataInlineKeyboardButton(
                            text = "Provider settings",
                            callbackData = providerSettingsData,
                        ),
                    ).chunked(size = 2).forEach(action = ::add)
                } else {
                    row {
                        dataButton(
                            text = "${unsuccessfulSymbol}Enabled",
                            data = enableData,
                        )
                    }
                }
                drawerDataButtonRow(
                    drawer = backDrawer,
                    chatId = chatId,
                )
            },
        )

        internalRepo.set(
            k = userId to messageId,
            v = chatId,
        )
    }

    /** Builds the provider selector, time limit and any controls specific to the active challenge. */
    private fun drawProviderSettings(
        it: ChatSettings
    ): InlineKeyboardMarkup {
        return inlineKeyboard {
            row {
                dataButton(
                    text = "Use expressions${successfulSymbol.takeIf { _ ->
                        it.captchaProvider is ExpressionCaptchaProvider
                    } ?: ""}",
                    data = useExpressionData,
                )
            }
            row {
                dataButton(
                    text = "Use slots${successfulSymbol.takeIf { _ ->
                        it.captchaProvider is SlotMachineCaptchaProvider
                    } ?: ""}",
                    data = useSlotsData,
                )
            }
            row {
                dataButton(
                    text = "Use simple button${successfulSymbol.takeIf { _ ->
                        it.captchaProvider is SimpleCaptchaProvider
                    } ?: ""}",
                    data = useSimpleData,
                )
            }
            row {
                dataButton(
                    text = "Captcha time: ${it.captchaProvider.checkTimeSpan.seconds} seconds",
                    data = providerCaptchaTimeData,
                )
            }
            when (val provider = it.captchaProvider) {
                is ExpressionCaptchaProvider -> {
                    row {
                        dataButton(
                            text = "Operand max: ${provider.maxPerNumber}",
                            data = expressionOperandMaxData,
                        )
                        dataButton(
                            text = "Operations: ${provider.operations}",
                            data = expressionOperationsData,
                        )
                    }
                    row {
                        dataButton(
                            text = "Answers: ${provider.answers}",
                            data = expressionAnswersData,
                        )
                        dataButton(
                            text = "Attempts: ${provider.attempts}",
                            data = expressionAttemptsData,
                        )
                    }
                }

                is SimpleCaptchaProvider, is SlotMachineCaptchaProvider -> Unit
            }
            row {
                inlineDataButton(
                    text = "Back",
                    chatId = it.chatId,
                    data = id,
                )
            }
        }
    }

    /**
     * Handles menu navigation and updates the policy only for messages with a stored target.
     * Numeric prompts suggest a range but accept any integer or `/cancel`.
     * Returning to the parent menu removes the message association.
     */
    override suspend fun BehaviourContext.setupReactions(koin: Koin) {
        suspend fun defaultListener(
            data: String,
            onComplete: suspend BehaviourContext.(ChatSettings, MessageDataCallbackQuery) -> Unit = { it, query ->
                query.message.chat.id.ifChatId { id ->
                    drawInlineButtons(
                        chatId = it.chatId,
                        userId = id,
                        messageId = query.message.messageId,
                        key = InlineButtonsKeys.Settings,
                    )
                }
            },
            onTrigger: suspend ChatSettings.() -> ChatSettings
        ) {
            onMessageDataCallbackQuery(
                initialFilter = {
                    it.data == data
                },
            ) {
                val replyChatId = it.message.chat.id.chatIdOrNull() ?: return@onMessageDataCallbackQuery
                val chatId = internalRepo.get(k = replyChatId to it.message.messageId) ?: return@onMessageDataCallbackQuery

                val chatSettings = chatsSettingsRepo.getById(id = chatId)

                val newChatSettings = onTrigger(chatSettings ?: ChatSettings(chatId = chatId))

                if (chatSettings == null) {
                    chatsSettingsRepo.create(newChatSettings)
                } else {
                    chatsSettingsRepo.update(
                        id = chatId,
                        value = newChatSettings,
                    )
                }

                runCatchingLogging {
                    onComplete(
                        newChatSettings,
                        it,
                    )
                }

                answer(callbackQuery = it)
            }
        }
        suspend fun defaultSubmenuListener(
            data: String,
            onTrigger: (ChatSettings) -> InlineKeyboardMarkup
        ) {
            onMessageDataCallbackQuery(
                initialFilter = {
                    it.data == data
                },
            ) {
                val replyChatId = it.message.chat.id.chatIdOrNull() ?: return@onMessageDataCallbackQuery
                val chatId = internalRepo.get(k = replyChatId to it.message.messageId) ?: return@onMessageDataCallbackQuery

                val chatSettings = chatsSettingsRepo.getById(id = chatId)

                edit(
                    message = it.message,
                    replyMarkup = onTrigger(chatSettings ?: ChatSettings(chatId = chatId)),
                )

                answer(callbackQuery = it)
            }
        }
        suspend fun defaultProviderNumberEditListener(
            data: String,
            title: String,
            minMax: IntRange? = null,
            onComplete: suspend BehaviourContext.(ChatSettings, MessageDataCallbackQuery) -> Unit = { it, query ->
                edit(
                    message = query.message,
                    replyMarkup = drawProviderSettings(it = it),
                )
            },
            onTrigger: suspend ChatSettings.(Int) -> ChatSettings
        ) {
            onMessageDataCallbackQuery(
                initialFilter = {
                    it.data == data
                },
            ) {
                val replyChatId = it.message.chat.id.chatIdOrNull() ?: return@onMessageDataCallbackQuery
                val chatId = internalRepo.get(k = replyChatId to it.message.messageId) ?: return@onMessageDataCallbackQuery

                val chatSettings = chatsSettingsRepo.getById(id = chatId)

                val shouldMessage by lazy {
                    "$title: You should type number${if (minMax == null) "" else " in range $minMax"} or use /cancel"
                }

                val sentMessage = reply(to = it.message.chatMessageOrNull() ?: error(message = "Message is expected to be an accessible ChatMessage")) {
                    +"$title: Type number${if (minMax == null) "" else " in range $minMax"} or use /cancel"
                }

                answer(callbackQuery = it)

                val newAmount = waitTextMessage().filter { message ->
                    message.sameChat(other = sentMessage) && (
                        message.content.text.let {
                            it == "/cancel" || (it.toIntOrNull() != null).also {
                                if (!it) {
                                    reply(
                                        to = message,
                                        text = shouldMessage,
                                    )
                                }
                            }
                        }
                    )
                }.map { message ->
                    message.content.text.toIntOrNull()
                }.first()

                if (newAmount == null) {
                    delete(message = sentMessage)
                    return@onMessageDataCallbackQuery
                }

                val newChatSettings = onTrigger(
                    chatSettings ?: ChatSettings(chatId = chatId),
                    newAmount,
                )

                if (chatSettings == null) {
                    chatsSettingsRepo.create(newChatSettings)
                } else {
                    chatsSettingsRepo.update(
                        id = chatId,
                        value = newChatSettings,
                    )
                }

                onComplete(
                    newChatSettings,
                    it,
                )

                edit(message = sentMessage) {
                    +"Edition done with $newAmount"
                }
            }
        }

        defaultListener(data = enableData) {
            copy(enabled = true)
        }
        defaultListener(data = disableData) {
            copy(enabled = false)
        }

        defaultListener(data = enableAutoRemoveEventsData) {
            copy(autoRemoveEvents = true)
        }
        defaultListener(data = disableAutoRemoveEventsData) {
            copy(autoRemoveEvents = false)
        }

        defaultListener(data = enableAutoRemoveCommandsData) {
            copy(autoRemoveCommands = true)
        }
        defaultListener(data = disableAutoRemoveCommandsData) {
            copy(autoRemoveCommands = false)
        }

        defaultListener(data = enableKickOnUnsuccessData) {
            copy(kickOnUnsuccess = true)
        }
        defaultListener(data = disableKickOnUnsuccessData) {
            copy(kickOnUnsuccess = false)
        }

        defaultListener(data = enableCASData) {
            copy(casEnabled = true)
        }
        defaultListener(data = disableCASData) {
            copy(casEnabled = false)
        }

        defaultListener(data = enableReactOnJoinRequestData) {
            copy(reactOnJoinRequest = true)
        }
        defaultListener(data = disableReactOnJoinRequestData) {
            copy(reactOnJoinRequest = false)
        }

        defaultListener(data = enableAutoPassKnownData) {
            copy(autoPassKnown = true)
        }
        defaultListener(data = disableAutoPassKnownData) {
            copy(autoPassKnown = false)
        }

        defaultListener(
            data = useExpressionData,
            onComplete = { settings, query ->
                edit(
                    message = query.message,
                    replyMarkup = drawProviderSettings(it = settings),
                )
            },
        ) {
            copy(captchaProvider = ExpressionCaptchaProvider())
        }
        defaultListener(
            data = useSlotsData,
            onComplete = { settings, query ->
                edit(
                    message = query.message,
                    replyMarkup = drawProviderSettings(it = settings),
                )
            },
        ) {
            copy(captchaProvider = SlotMachineCaptchaProvider())
        }
        defaultListener(
            data = useSimpleData,
            onComplete = { settings, query ->
                edit(
                    message = query.message,
                    replyMarkup = drawProviderSettings(it = settings),
                )
            },
        ) {
            copy(captchaProvider = SimpleCaptchaProvider())
        }

        defaultProviderNumberEditListener(
            data = providerCaptchaTimeData,
            title = "Captcha solution time (in seconds)",
            minMax = 15 .. 300,
        ) {
            copy(
                captchaProvider = when (captchaProvider) {
                    is ExpressionCaptchaProvider -> captchaProvider.copy(
                        checkTimeSeconds = it,
                    )
                    is SimpleCaptchaProvider -> captchaProvider.copy(
                        checkTimeSeconds = it,
                    )
                    is SlotMachineCaptchaProvider -> captchaProvider.copy(
                        checkTimeSeconds = it,
                    )
                },
            )
        }

        defaultProviderNumberEditListener(
            data = expressionOperandMaxData,
            title = "Max operand value",
            minMax = 1 .. 1000,
        ) {
            copy(
                captchaProvider = when (captchaProvider) {
                    is ExpressionCaptchaProvider -> captchaProvider.copy(
                        maxPerNumber = it,
                    )
                    is SimpleCaptchaProvider -> captchaProvider
                    is SlotMachineCaptchaProvider -> captchaProvider
                },
            )
        }

        defaultProviderNumberEditListener(
            data = expressionOperationsData,
            title = "Operations amount",
            minMax = 2 .. 10,
        ) {
            copy(
                captchaProvider = when (captchaProvider) {
                    is ExpressionCaptchaProvider -> captchaProvider.copy(
                        operations = it,
                    )
                    is SimpleCaptchaProvider -> captchaProvider
                    is SlotMachineCaptchaProvider -> captchaProvider
                },
            )
        }

        defaultProviderNumberEditListener(
            data = expressionAnswersData,
            title = "Presented answers amount",
            minMax = 1 .. 10,
        ) {
            copy(
                captchaProvider = when (captchaProvider) {
                    is ExpressionCaptchaProvider -> captchaProvider.copy(
                        answers = it,
                    )
                    is SimpleCaptchaProvider -> captchaProvider
                    is SlotMachineCaptchaProvider -> captchaProvider
                },
            )
        }

        defaultProviderNumberEditListener(
            data = expressionAttemptsData,
            title = "Available attempts amount",
            minMax = 1 .. 10,
        ) {
            copy(
                captchaProvider = when (captchaProvider) {
                    is ExpressionCaptchaProvider -> captchaProvider.copy(
                        attempts = it,
                    )
                    is SimpleCaptchaProvider -> captchaProvider
                    is SlotMachineCaptchaProvider -> captchaProvider
                },
            )
        }

        defaultSubmenuListener(
            data = providerSettingsData,
            onTrigger = ::drawProviderSettings,
        )

        onMessageDataCallbackQuery {
            val (_, data) = extractChatIdAndData(data = it.data) ?: return@onMessageDataCallbackQuery
            val replyChatId = it.message.chat.id.chatIdOrNull() ?: return@onMessageDataCallbackQuery
            if (data == backDrawer.id) {
                internalRepo.unset(replyChatId to it.message.messageId)
            }
            answer(callbackQuery = it)
        }
    }
}
