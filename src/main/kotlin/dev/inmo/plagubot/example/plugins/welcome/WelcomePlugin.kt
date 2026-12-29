package dev.inmo.plagubot.example.plugins.welcome

import dev.inmo.kslog.common.logger
import dev.inmo.plagubot.Plugin
import dev.inmo.plagubot.database
import dev.inmo.plagubot.example.plugins.welcome.db.WelcomeTable
import dev.inmo.plagubot.example.plugins.welcome.model.ChatSettings
import dev.inmo.plagubot.example.plugins.welcome.model.sendWelcome
import dev.inmo.plagubot.plugins.commands.full
import dev.inmo.plagubot.plugins.inline.buttons.InlineButtonsDrawer
import dev.inmo.tgbotapi.extensions.api.answers.answer
import dev.inmo.tgbotapi.extensions.api.delete
import dev.inmo.tgbotapi.extensions.api.edit.edit
import dev.inmo.tgbotapi.extensions.api.send.reply
import dev.inmo.tgbotapi.extensions.api.send.send
import dev.inmo.tgbotapi.extensions.behaviour_builder.BehaviourContext
import dev.inmo.tgbotapi.extensions.behaviour_builder.expectations.waitAnyContentMessage
import dev.inmo.tgbotapi.extensions.behaviour_builder.expectations.waitMessageDataCallbackQuery
import dev.inmo.tgbotapi.extensions.behaviour_builder.oneOf
import dev.inmo.tgbotapi.extensions.behaviour_builder.parallel
import dev.inmo.tgbotapi.extensions.behaviour_builder.triggers_handling.onCommand
import dev.inmo.tgbotapi.extensions.behaviour_builder.triggers_handling.onNewChatMembers
import dev.inmo.tgbotapi.extensions.utils.extensions.sameChat
import dev.inmo.tgbotapi.extensions.utils.extensions.sameMessage
import dev.inmo.tgbotapi.extensions.utils.ifCommonGroupContentMessage
import dev.inmo.tgbotapi.extensions.utils.types.buttons.dataButton
import dev.inmo.tgbotapi.extensions.utils.types.buttons.flatInlineKeyboard
import dev.inmo.tgbotapi.libraries.cache.admins.AdminsCacheAPI
import dev.inmo.tgbotapi.types.BotCommand
import dev.inmo.tgbotapi.types.FullChatIdentifierSerializer
import dev.inmo.tgbotapi.types.IdChatIdentifier
import dev.inmo.tgbotapi.types.MilliSeconds
import dev.inmo.tgbotapi.types.chat.GroupChat
import dev.inmo.tgbotapi.types.commands.BotCommandScope
import dev.inmo.tgbotapi.types.message.abstracts.CommonGroupContentMessage
import dev.inmo.tgbotapi.types.message.content.MessageContent
import dev.inmo.tgbotapi.utils.bold
import dev.inmo.tgbotapi.utils.regular
import dev.inmo.tgbotapi.utils.underline
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.koin.core.Koin
import org.koin.core.module.Module
import org.koin.core.qualifier.named
import org.koin.dsl.binds

/** Lets group administrators choose a message for the bot to copy when members join. */
@Serializable
class WelcomePlugin : Plugin {
    /** Configuration key and callback data for the private `/welcome` prompt. */
    companion object {
        /** Optional section in the bot's root configuration. */
        private const val pluginConfigSectionName = "welcome"

        /** Closes the prompt without changing the saved welcome message. */
        private const val cancelData = "cancel"

        /** Removes the group's saved welcome message. */
        private const val unsetData = "unset"
    }

    /** Logger associated with this plugin instance. */
    private val log = logger

    /**
     * Defaults used when the bot configuration omits the `welcome` section.
     *
     * @param recheckOfAdmin Delay in milliseconds between administrator checks.
     * @param recacheChatId Optional chat for forwarding the source message during a copy retry.
     */
    @Serializable
    private class Config(
        /** Check interval while a private setup prompt is open. */
        val recheckOfAdmin: MilliSeconds = 60000L,

        /** A null value disables forwarding for retries. */
        @Serializable(FullChatIdentifierSerializer::class)
        val recacheChatId: IdChatIdentifier? = null
    )

    /** Registers the welcome settings, storage, administrator command and inline menu in Koin. */
    override fun Module.setupDI(config: JsonObject) {
        single {
            val section = get<JsonObject>()[pluginConfigSectionName] ?: return@single Config()
            get<Json>().decodeFromJsonElement(
                deserializer = Config.serializer(),
                element = section,
            )
        }

        single {
            WelcomeTable(database = database)
        }
        single(qualifier = named(name = "welcome")) {
            BotCommand(
                command = "welcome",
                description = "Use to setup welcome message",
            ).full(scope = BotCommandScope.AllChatAdministrators)
        }
        single(qualifier = named(name = "welcome")) {
            WelcomeInlineButtons(
                backDrawer = get(),
                welcomeTable = get(),
                recacheChatId = get<Config>().recacheChatId,
            )
        } binds arrayOf(
            InlineButtonsDrawer::class,
        )
    }

    /**
     * Prompts the group administrator privately and ignores commands from other members.
     * While waiting for a button action or the next private message, periodically rechecks administrator status.
     */
    private suspend fun BehaviourContext.handleWelcomeCommand(
        adminsCacheAPI: AdminsCacheAPI,
        welcomeTable: WelcomeTable,
        config: Config,
        groupMessage: CommonGroupContentMessage<MessageContent>
    ) {
        val user = groupMessage.user

        if (adminsCacheAPI.isAdmin(
            chatId = groupMessage.chat.id,
            userId = user.id,
        )) {
            val previousMessage = welcomeTable.get(chatId = groupMessage.chat.id)
            val sentMessage = send(
                chat = user,
                replyMarkup = flatInlineKeyboard {
                    if (previousMessage != null) {
                        dataButton(
                            text = "Unset",
                            data = unsetData,
                        )
                    }
                    dataButton(
                        text = "Cancel",
                        data = cancelData,
                    )
                },
            ) {
                regular(text = "Ok, send me the message which should be used as welcome message for chat ")
                underline(text = groupMessage.chat.title)
            }

            oneOf(
                parallel {
                    val query = waitMessageDataCallbackQuery().filter {
                        it.data == unsetData && it.message.sameMessage(other = sentMessage)
                    }.first()

                    edit(message = sentMessage) {
                        if (welcomeTable.unset(chatId = groupMessage.chat.id) != null) {
                            regular(text = "Welcome message has been removed for chat ")
                            underline(text = groupMessage.chat.title)
                        } else {
                            regular(text = "Something went wrong on welcome message unsetting for chat ")
                            underline(text = groupMessage.chat.title)
                        }
                    }

                    answer(callbackQuery = query)
                },
                parallel {
                    val query = waitMessageDataCallbackQuery().filter {
                        it.data == cancelData && it.message.sameMessage(other = sentMessage)
                    }.first()

                    edit(message = sentMessage) {
                        regular(text = "You have cancelled change of welcome message for chat ")
                        underline(text = groupMessage.chat.title)
                    }

                    answer(callbackQuery = query)
                },
                parallel {
                    val message = waitAnyContentMessage().filter {
                        it.sameChat(other = sentMessage)
                    }.first()

                    val success = welcomeTable.set(
                        chatSettings = ChatSettings(
                            targetChatId = groupMessage.chat.id,
                            sourceChatId = message.chat.id,
                            sourceMessageId = message.messageId,
                        ),
                    )

                    reply(to = message) {
                        if (success) {
                            regular(text = "Welcome message has been changed for chat ")
                            underline(text = groupMessage.chat.title)
                            regular(text = ".\n\n")
                            bold(text = "Please, do not delete this message if you want it to work and don't stop this bot to keep welcome message works right")
                        } else {
                            regular(text = "Something went wrong on welcome message changing for chat ")
                            underline(text = groupMessage.chat.title)
                        }
                    }
                    delete(message = sentMessage)
                },
                parallel {
                    while (isActive) {
                        delay(timeMillis = config.recheckOfAdmin)

                        if (adminsCacheAPI.isAdmin(
                            chatId = groupMessage.chat.id,
                            userId = user.id,
                        )) {
                            edit(
                                message = sentMessage,
                                text = "Sorry, but you are not admin in chat ${groupMessage.chat.title} anymore",
                            )
                            break
                        }
                    }
                },
            )
        }
    }

    /** Starts private setup from a group `/welcome` command and copies the saved greeting on joins. */
    override suspend fun BehaviourContext.setupBotPlugin(koin: Koin) {
        val config = koin.get<Config>()

        val welcomeTable = koin.get<WelcomeTable>()
        val adminsCacheAPI = koin.get<AdminsCacheAPI>()

        onCommand(
            command = "welcome",
            initialFilter = {
                it.chat is GroupChat
            },
            // The prompt is private. Its chat and message ID are checked in handleWelcomeCommand.
            subcontextUpdatesFilter = null,
        ) {
            it.ifCommonGroupContentMessage { groupMessage ->
                launch {
                    handleWelcomeCommand(
                        adminsCacheAPI = adminsCacheAPI,
                        welcomeTable = welcomeTable,
                        config = config,
                        groupMessage = groupMessage,
                    )
                }
            }
        }

        onNewChatMembers {
            val chatSettings = welcomeTable.get(chatId = it.chat.id) ?: return@onNewChatMembers

            chatSettings.sendWelcome(
                bot = this,
                recacheChatId = config.recacheChatId,
                targetChatId = it.chat.id,
                replyTo = it.messageId,
            )
        }
    }
}
