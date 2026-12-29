package dev.inmo.plagubot.example.plugins.bans

import com.benasher44.uuid.uuid4
import dev.inmo.micro_utils.common.Either
import dev.inmo.micro_utils.common.either
import dev.inmo.micro_utils.common.mapOnFirst
import dev.inmo.micro_utils.common.mapOnSecond
import dev.inmo.micro_utils.common.onFirst
import dev.inmo.micro_utils.common.onSecond
import dev.inmo.micro_utils.coroutines.runCatchingLogging
import dev.inmo.micro_utils.koin.singleWithBinds
import dev.inmo.micro_utils.repos.add
import dev.inmo.micro_utils.repos.set
import dev.inmo.plagubot.Plugin
import dev.inmo.plagubot.database
import dev.inmo.plagubot.example.plugins.bans.db.ChatsSettingsTable
import dev.inmo.plagubot.example.plugins.bans.db.WarningsTable
import dev.inmo.plagubot.example.plugins.bans.db.chatsSettingsTable
import dev.inmo.plagubot.example.plugins.bans.db.warningsTable
import dev.inmo.plagubot.example.plugins.bans.models.ChatSettings
import dev.inmo.plagubot.example.plugins.bans.models.WorkMode
import dev.inmo.plagubot.example.plugins.bans.utils.checkBanPluginEnabled
import dev.inmo.plagubot.plugins.commands.BotCommandFullInfo
import dev.inmo.plagubot.plugins.commands.CommandsKeeperKey
import dev.inmo.tgbotapi.abstracts.FromUser
import dev.inmo.tgbotapi.extensions.api.chat.members.banChatMember
import dev.inmo.tgbotapi.extensions.api.chat.members.banChatSenderChat
import dev.inmo.tgbotapi.extensions.api.chat.members.getChatMember
import dev.inmo.tgbotapi.extensions.api.send.reply
import dev.inmo.tgbotapi.extensions.behaviour_builder.BehaviourContext
import dev.inmo.tgbotapi.extensions.behaviour_builder.triggers_handling.onCommand
import dev.inmo.tgbotapi.extensions.behaviour_builder.utils.marker_factories.ByUserMessageMarkerFactory
import dev.inmo.tgbotapi.extensions.utils.userOrNull
import dev.inmo.tgbotapi.libraries.cache.admins.AdminsCacheAPI
import dev.inmo.tgbotapi.libraries.cache.admins.doAfterVerification
import dev.inmo.tgbotapi.libraries.cache.admins.verifyMessageFromAdmin
import dev.inmo.tgbotapi.types.BotCommand
import dev.inmo.tgbotapi.types.chat.Bot
import dev.inmo.tgbotapi.types.chat.ChannelChat
import dev.inmo.tgbotapi.types.chat.User
import dev.inmo.tgbotapi.types.chat.member.AdministratorChatMember
import dev.inmo.tgbotapi.types.commands.BotCommandScope
import dev.inmo.tgbotapi.types.message.abstracts.*
import dev.inmo.tgbotapi.types.message.content.TextContent
import dev.inmo.tgbotapi.types.message.textsources.BotCommandTextSource
import dev.inmo.tgbotapi.types.message.textsources.boldTextSource
import dev.inmo.tgbotapi.types.message.textsources.codeTextSource
import dev.inmo.tgbotapi.types.message.textsources.mentionTextSource
import dev.inmo.tgbotapi.types.message.textsources.plus
import dev.inmo.tgbotapi.types.message.textsources.regularTextSource
import dev.inmo.tgbotapi.utils.bold
import dev.inmo.tgbotapi.utils.mention
import dev.inmo.tgbotapi.utils.regular
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import org.koin.core.Koin
import org.koin.core.module.Module
import org.koin.core.qualifier.named

/** Matches the command for banning the sender of a replied-to message. */
private val banCommandRegex = Regex(pattern = "ban")

/** Matches the command that changes the chat's warning threshold. */
private val setChatWarningsCountCommandRegex = Regex(pattern = "set_chat_warnings_count")

/** Command name used to register the threshold command and find its argument. */
private val setChatWarningsCountCommand = "set_chat_warnings_count"

/** Aliases for warning a sender or alerting the chat administrators. */
private val warningCommands = listOf(
    "warn",
    "warning",
)

/** Aliases for removing one warning from the sender of a replied-to message. */
private val unwarningCommands = listOf(
    "unwarn",
    "unwarning",
)

/** Matches any registered command for removing a warning. */
private val unwarningCommandRegex = Regex(
    pattern = "(${unwarningCommands.joinToString(
        separator = ")|(",
        prefix = "(",
        postfix = ")",
    )})",
)

/** Matches any registered command for issuing a warning. */
private val warningCommandRegex = Regex(
    pattern = "(${warningCommands.joinToString(
        separator = ")|(",
        prefix = "(",
        postfix = ")",
    )})",
)

/** Shows the warning count for the caller or the sender of a replied-to message. */
private const val countWarningsCommand = "ban_count_warns"

/** Command advertised to administrators for disabling moderation. */
internal const val disableCommand = "disable_ban_plugin"

/** Command advertised in the administrator menu and in replies about disabled moderation. */
internal const val enableCommand = "enable_ban_plugin"

/** Command advertised to administrators for banning a sender directly. */
internal const val banCommand = "ban"

/** Manages warnings and bans for group members and channels posting in groups. */
@Serializable
class BanPlugin : Plugin {
    /** Registers the repositories, inline settings drawer and scoped command descriptions. */
    override fun Module.setupDI(config: JsonObject) {
        single(qualifier = named(name = "warningsTable")) {
            database.warningsTable
        }
        single(qualifier = named(name = "chatsSettingsTable")) {
            database.chatsSettingsTable
        }
        singleWithBinds(qualifier = named(name = "BanPluginSettingsProvider")) {
            BansInlineButtonsDrawer(
                backDrawer = get(),
                adminsApi = get(),
                chatsSettings = get<ChatsSettingsTable>(qualifier = named(name = "chatsSettingsTable")),
            )
        }

        single(qualifier = named(name = uuid4().toString())) {
            BotCommandFullInfo(
                key = CommandsKeeperKey(scope = BotCommandScope.AllChatAdministrators),
                command = BotCommand(
                    command = setChatWarningsCountCommand,
                    description = "Set group chat warnings per user until his ban",
                ),
            )
        }
        single(qualifier = named(name = uuid4().toString())) {
            BotCommandFullInfo(
                key = CommandsKeeperKey(scope = BotCommandScope.AllChatAdministrators),
                command = BotCommand(
                    command = disableCommand,
                    description = "Disable ban plugin for current chat",
                ),
            )
        }
        single(qualifier = named(name = uuid4().toString())) {
            BotCommandFullInfo(
                key = CommandsKeeperKey(scope = BotCommandScope.AllChatAdministrators),
                command = BotCommand(
                    command = enableCommand,
                    description = "Enable ban plugin for current chat",
                ),
            )
        }
        single(qualifier = named(name = uuid4().toString())) {
            BotCommandFullInfo(
                key = CommandsKeeperKey(scope = BotCommandScope.AllChatAdministrators),
                command = BotCommand(
                    command = banCommand,
                    description = "Ban user in reply",
                ),
            )
        }
        warningCommands.forEach { command ->
            single(qualifier = named(name = uuid4().toString())) {
                BotCommandFullInfo(
                    key = CommandsKeeperKey(scope = BotCommandScope.AllGroupChats),
                    command = BotCommand(
                        command = command,
                        description = "Warn user about some violation",
                    ),
                )
            }
        }
        unwarningCommands.forEach { command ->
            single(qualifier = named(name = uuid4().toString())) {
                BotCommandFullInfo(
                    key = CommandsKeeperKey(scope = BotCommandScope.AllChatAdministrators),
                    command = BotCommand(
                        command = command,
                        description = "Remove warning for user",
                    ),
                )
            }
        }
        single(qualifier = named(name = uuid4().toString())) {
            BotCommandFullInfo(
                key = CommandsKeeperKey(scope = BotCommandScope.AllGroupChats),
                command = BotCommand(
                    command = countWarningsCommand,
                    description = "Use with reply (or just call to get know about you) to get warnings count",
                ),
            )
        }
    }

    /**
     * Installs group command handlers using the repositories and administrator cache from [koin].
     * Administrators can switch moderation on or off for everyone, even when commands are disabled.
     * Members can alert administrators. Administrator warnings count toward the ban threshold.
     */
    override suspend fun BehaviourContext.setupBotPlugin(koin: Koin) {
        val warningsRepository = koin.get<WarningsTable>(qualifier = named(name = "warningsTable"))
        val chatsSettings = koin.get<ChatsSettingsTable>(qualifier = named(name = "chatsSettingsTable"))
        val adminsApi = koin.get<AdminsCacheAPI>()

        suspend fun sayUserHisWarnings(
            message: ChatMessage,
            userInReply: Either<User, ChannelChat>,
            settings: ChatSettings,
            warnings: Long,
        ) {
            reply(
                to = message,
            ) {
                userInReply.onFirst { userInReply ->
                    mention(
                        text = "${userInReply.lastName}  ${userInReply.firstName}",
                        user = userInReply,
                    )
                }.onSecond {
                    +it.title
                }
                regular(text = " You have ")
                bold(text = "${settings.warningsUntilBan - warnings}")
                regular(text = " warnings until ban")
            }
        }
        suspend fun BehaviourContext.getChatSettings(
            fromMessage: ChatMessage,
            sentByAdmin: Boolean
        ): ChatSettings? {
            val chatSettings = chatsSettings.get(k = fromMessage.chat.id) ?: ChatSettings()
            return if (!checkBanPluginEnabled(
                sourceMessage = fromMessage,
                chatSettings = chatSettings,
                fromAdmin = sentByAdmin,
            )) {
                null
            } else {
                chatSettings
            }
        }

        listOf(
            enableCommand to WorkMode.Enabled,
            disableCommand to WorkMode.Disabled,
        ).forEach { (command, mode) ->
            onCommand(command = command) { message ->
                if (message is GroupContentMessage<TextContent>) {
                    message.doAfterVerification(adminsCacheAPI = adminsApi) {
                        val chatId = message.chat.id
                        val settings = chatsSettings.get(k = chatId) ?: ChatSettings()
                        chatsSettings.set(
                            k = chatId,
                            v = settings.copy(workMode = mode),
                        )
                        reply(
                            to = message,
                            text = if (mode == WorkMode.Enabled) {
                                "Ban plugin is enabled for everyone in this chat"
                            } else {
                                "Ban plugin is disabled in this chat"
                            },
                        )
                    }
                }
            }
        }

        onCommand(
            commandRegex = warningCommandRegex,
            requireOnlyCommandInMessage = false,
        ) { commandMessage ->
            if (commandMessage is GroupContentMessage<TextContent>) {
                val admins = adminsApi.getChatAdmins(chatId = commandMessage.chat.id) ?: return@onCommand
                val sentByAdmin = adminsApi.verifyMessageFromAdmin(message = commandMessage)
                val chatSettings = getChatSettings(
                    fromMessage = commandMessage,
                    sentByAdmin = sentByAdmin,
                ) ?: return@onCommand

                val userInReply = (commandMessage.replyTo as? CommonGroupContentMessage<*>)?.user
                val channelInReply = (commandMessage.replyTo as? UnconnectedFromChannelGroupContentMessage<*>)?.channel
                val chatId = userInReply?.id ?: channelInReply?.id ?: run {
                    reply(
                        to = commandMessage,
                    ) {
                        regular(text = "You should reply some message to warn the user or channel who sent it")
                    }
                    return@onCommand
                }
                val userInReplyIsAnAdmin = let {
                    userInReply != null && (admins.any {
                        it.user.id == userInReply.id
                    } || (userInReply is Bot && getChatMember(
                        chatId = commandMessage.chat.id,
                        userId = userInReply.id,
                    ) is AdministratorChatMember))
                }

                if (sentByAdmin) {
                    if (!chatSettings.allowWarnAdmins && userInReply != null && userInReplyIsAnAdmin) {
                        reply(
                            to = commandMessage,
                            entities = regularTextSource(text = "User ") + mentionTextSource(user = userInReply) + " can't be warned - he is an admin",
                        )
                        return@onCommand
                    }
                    val key = commandMessage.chat.id to chatId
                    warningsRepository.add(
                        k = key,
                        commandMessage.messageId,
                    )
                    val warnings = warningsRepository.count(k = key)
                    if (warnings >= chatSettings.warningsUntilBan) {
                        when {
                            userInReply != null -> {
                                val banned = runCatchingLogging {
                                    banChatMember(
                                        chat = commandMessage.chat,
                                        user = userInReply,
                                    )
                                }.isSuccess
                                reply(
                                    to = commandMessage,
                                    separator = " ",
                                ) {
                                    +"User" + mention(
                                        user = userInReply,
                                    ) + "has${if (banned) " " else " not "}been banned"
                                }
                            }
                            channelInReply != null -> {
                                val banned = runCatchingLogging {
                                    banChatSenderChat(
                                        chat = commandMessage.chat,
                                        senderChatId = channelInReply.id,
                                    )
                                }.isSuccess
                                reply(
                                    to = commandMessage,
                                    separator = " ",
                                ) {
                                    +"Channel ${channelInReply.title} has${if (banned) " " else " not "}been banned"
                                }
                            }
                        }
                    } else {
                        sayUserHisWarnings(
                            message = commandMessage,
                            userInReply = (userInReply ?: channelInReply)?.either() ?: return@onCommand,
                            settings = chatSettings,
                            warnings = warnings,
                        )
                    }
                } else {
                    reply(
                        to = commandMessage,
                    ) {
                        admins.let { usersAdmins ->
                            usersAdmins.mapIndexed { i, it ->
                                mention(
                                    text = "${it.user.lastName} ${it.user.firstName}",
                                    user = it.user,
                                )
                                if (usersAdmins.lastIndex != i) {
                                    regular(text = ", ")
                                }
                            }
                        }
                    }
                }
            }
        }
        onCommand(
            commandRegex = unwarningCommandRegex,
            requireOnlyCommandInMessage = false,
        ) { commandMessage ->
            if (commandMessage is GroupContentMessage<TextContent>) {
                val admins = adminsApi.getChatAdmins(chatId = commandMessage.chat.id) ?: return@onCommand
                val sentByAdmin = commandMessage is AnonymousGroupContentMessage ||
                    (commandMessage is CommonGroupContentMessage && admins.any {
                        it.user.id == commandMessage.user.id
                    })
                val chatSettings = getChatSettings(
                    fromMessage = commandMessage,
                    sentByAdmin = sentByAdmin,
                ) ?: return@onCommand

                val userInReply = (commandMessage.replyTo as? CommonGroupContentMessage<*>)?.user
                val channelInReply = (commandMessage.replyTo as? UnconnectedFromChannelGroupContentMessage<*>)?.channel
                val chatId = userInReply?.id ?: channelInReply?.id ?: return@onCommand // add handling
                val userOrChannel: Either<User, ChannelChat> = (userInReply ?: channelInReply)?.either() ?: return@onCommand

                if (sentByAdmin) {
                    val key = commandMessage.chat.id to chatId
                    val warnings = warningsRepository.getAll(k = key)
                    if (warnings.isNotEmpty()) {
                        warningsRepository.clear(k = key)
                        warningsRepository.add(
                            k = key,
                            v = warnings.dropLast(n = 1),
                        )
                        sayUserHisWarnings(
                            message = commandMessage,
                            userInReply = userOrChannel,
                            settings = chatSettings,
                            warnings = warnings.size - 1L,
                        )
                    } else {
                        reply(
                            to = commandMessage,
                            entities = listOf(element = regularTextSource(text = "User or channel have no warns")),
                        )
                    }
                } else {
                    reply(
                        to = commandMessage,
                        entities = listOf(element = regularTextSource(text = "Sorry, you are not allowed for this action")),
                    )
                }
            }
        }
        onCommand(
            commandRegex = setChatWarningsCountCommandRegex,
            requireOnlyCommandInMessage = false,
            markerFactory = ByUserMessageMarkerFactory,
        ) { commandMessage ->
            if (commandMessage is GroupContentMessage<TextContent>) {
                val admins = adminsApi.getChatAdmins(chatId = commandMessage.chat.id) ?: return@onCommand
                val sentByAdmin = commandMessage is AnonymousGroupContentMessage ||
                    (commandMessage is CommonGroupContentMessage && admins.any {
                        it.user.id == commandMessage.user.id
                    })
                val chatSettings = getChatSettings(
                    fromMessage = commandMessage,
                    sentByAdmin = sentByAdmin,
                ) ?: return@onCommand

                var newCount: Int? = null
                for (textSource in commandMessage.content.textSources.dropWhile {
                    it !is BotCommandTextSource || it.command != setChatWarningsCountCommand
                }) {
                    val potentialCount = textSource.source.trim().toIntOrNull()
                    if (potentialCount != null) {
                        newCount = potentialCount
                        break
                    }
                }
                if (newCount == null || newCount < 1) {
                    reply(
                        to = commandMessage,
                        entities = listOf(
                            regularTextSource(text = "Usage: "),
                            codeTextSource(code = "/$setChatWarningsCountCommand 3"),
                            regularTextSource(text = " (or any other number more than 0)"),
                        ),
                    )
                    return@onCommand
                }
                if (sentByAdmin) {
                    chatsSettings.set(
                        k = commandMessage.chat.id,
                        v = chatSettings.copy(warningsUntilBan = newCount),
                    )
                    reply(
                        to = commandMessage,
                        entities = listOf(element = regularTextSource(text = "Now warnings count is $newCount")),
                    )
                } else {
                    reply(
                        to = commandMessage,
                        entities = listOf(element = regularTextSource(text = "Sorry, you are not allowed for this action")),
                    )
                }
            }
        }

        onCommand(
            command = countWarningsCommand,
            requireOnlyCommandInMessage = true,
            markerFactory = ByUserMessageMarkerFactory,
        ) { commandMessage ->
            if (commandMessage is GroupContentMessage<TextContent>) {
                val replyMessage = commandMessage.replyTo
                val messageToSearch = replyMessage ?: commandMessage
                val user = when (messageToSearch) {
                    is CommonGroupContentMessage<*> -> messageToSearch.user
                    is UnconnectedFromChannelGroupContentMessage<*> -> messageToSearch.channel
                    else -> {
                        reply(to = commandMessage) {
                            regular(text = "Only common messages of users are allowed in reply for this command and to be called with this command")
                        }
                        return@onCommand
                    }
                }
                val count = warningsRepository.count(k = messageToSearch.chat.id to user.id)
                val maxCount = (chatsSettings.get(k = messageToSearch.chat.id) ?: ChatSettings()).warningsUntilBan
                val mention = (user.userOrNull())?.let {
                    it.mentionTextSource(text = "${it.firstName} ${it.lastName}")
                } ?: (user as? ChannelChat)?.title?.let(block = ::regularTextSource) ?: return@onCommand
                reply(
                    to = commandMessage,
                    entities = regularTextSource(text = "User ") + mention + " have " + boldTextSource(text = "$count/$maxCount") + " (" + boldTextSource(text = "${maxCount - count}") + " left until ban)",
                )
            }
        }

        onCommand(
            commandRegex = banCommandRegex,
            requireOnlyCommandInMessage = true,
        ) { commandMessage ->
            if (commandMessage is GroupContentMessage<TextContent>) {
                commandMessage.doAfterVerification(adminsCacheAPI = adminsApi) {
                    val chatId = commandMessage.chat.id
                    val chatSettings = chatsSettings.get(k = chatId) ?: ChatSettings()
                    if (chatSettings.workMode is WorkMode.EnabledForAdmins) {

                        val userInReply: Either<User, ChannelChat> = when (val reply = commandMessage.replyTo) {
                            is FromUser -> reply.from
                            is UnconnectedFromChannelGroupContentMessage<*> -> reply.channel
                            else -> {
                                reply(
                                    to = commandMessage,
                                    text = "Use with reply to some message for user ban",
                                )
                                return@doAfterVerification
                            }
                        }.either()

                        val banned = runCatchingLogging {
                            userInReply.onFirst {
                                banChatMember(
                                    chat = commandMessage.chat,
                                    userId = it.id,
                                )
                            }.onSecond {
                                banChatSenderChat(
                                    chat = commandMessage.chat,
                                    senderChatId = it.id,
                                )
                            }
                        }.isSuccess

                        if (banned) {
                            val mention = userInReply.mapOnFirst {
                                mentionTextSource(user = it)
                            } ?: userInReply.mapOnSecond {
                                regularTextSource(text = it.title)
                            } ?: return@doAfterVerification
                            reply(to = commandMessage) {
                                +"User " + mention + " has been banned"
                            }
                        }
                    }
                }
            }
        }
    }
}
