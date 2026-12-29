package dev.inmo.plagubot.example.plugins.captcha

import com.benasher44.uuid.uuid4
import dev.inmo.micro_utils.coroutines.launchLoggingDropExceptions
import dev.inmo.micro_utils.coroutines.runCatchingLogging
import dev.inmo.micro_utils.koin.singleWithRandomQualifier
import dev.inmo.micro_utils.repos.create
import dev.inmo.plagubot.Plugin
import dev.inmo.plagubot.database
import dev.inmo.plagubot.example.plugins.captcha.cas.CASChecker
import dev.inmo.plagubot.example.plugins.captcha.cas.KtorCASChecker
import dev.inmo.plagubot.example.plugins.captcha.db.CaptchaChatsSettingsRepo
import dev.inmo.plagubot.example.plugins.captcha.db.UsersPassInfoRepo
import dev.inmo.plagubot.example.plugins.captcha.provider.CaptchaProvider.ExpressionCaptchaProvider
import dev.inmo.plagubot.example.plugins.captcha.provider.CaptchaProvider.SimpleCaptchaProvider
import dev.inmo.plagubot.example.plugins.captcha.provider.CaptchaProvider.SlotMachineCaptchaProvider
import dev.inmo.plagubot.example.plugins.captcha.settings.ChatSettings
import dev.inmo.plagubot.example.plugins.captcha.settings.InlineSettings
import dev.inmo.plagubot.plugins.commands.BotCommandFullInfo
import dev.inmo.plagubot.plugins.commands.CommandsKeeperKey
import dev.inmo.plagubot.plugins.inline.buttons.InlineButtonsDrawer
import dev.inmo.tgbotapi.extensions.api.chat.invite_links.approveChatJoinRequest
import dev.inmo.tgbotapi.extensions.api.chat.invite_links.declineChatJoinRequest
import dev.inmo.tgbotapi.extensions.api.chat.members.banChatMember
import dev.inmo.tgbotapi.extensions.api.chat.members.restrictChatMember
import dev.inmo.tgbotapi.extensions.api.delete
import dev.inmo.tgbotapi.extensions.api.deleteMessage
import dev.inmo.tgbotapi.extensions.api.send.reply
import dev.inmo.tgbotapi.extensions.api.send.send
import dev.inmo.tgbotapi.extensions.api.send.sendMessage
import dev.inmo.tgbotapi.extensions.behaviour_builder.BehaviourContext
import dev.inmo.tgbotapi.extensions.behaviour_builder.triggers_handling.onChatJoinRequest
import dev.inmo.tgbotapi.extensions.behaviour_builder.triggers_handling.onCommand
import dev.inmo.tgbotapi.extensions.behaviour_builder.triggers_handling.onNewChatMembers
import dev.inmo.tgbotapi.extensions.utils.extensions.parseCommandsWithArgs
import dev.inmo.tgbotapi.extensions.utils.groupChatOrNull
import dev.inmo.tgbotapi.libraries.cache.admins.AdminsCacheAPI
import dev.inmo.tgbotapi.libraries.cache.admins.doAfterVerification
import dev.inmo.tgbotapi.types.BotCommand
import dev.inmo.tgbotapi.types.chat.Chat
import dev.inmo.tgbotapi.types.chat.GroupChat
import dev.inmo.tgbotapi.types.chat.LeftRestrictionsChatPermissions
import dev.inmo.tgbotapi.types.chat.RestrictionsChatPermissions
import dev.inmo.tgbotapi.types.chat.User
import dev.inmo.tgbotapi.types.commands.BotCommandScope
import dev.inmo.tgbotapi.types.message.abstracts.ChatMessage
import dev.inmo.tgbotapi.utils.buildEntities
import dev.inmo.tgbotapi.utils.link
import dev.inmo.tgbotapi.utils.mention
import io.ktor.client.HttpClient
import korlibs.time.DateTime
import kotlinx.coroutines.delay
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import org.koin.core.Koin
import org.koin.core.module.Module
import org.koin.core.qualifier.named
import org.koin.dsl.binds

/** Admin command to delete captcha commands after processing. */
private const val enableAutoDeleteCommands = "captcha_auto_delete_commands_on"
/** Admin command to keep captcha commands in the chat. */
private const val disableAutoDeleteCommands = "captcha_auto_delete_commands_off"
/** Admin command to delete the service message announcing new members. */
private const val enableAutoDeleteServiceMessages = "captcha_auto_delete_events_on"
/** Admin command to keep service messages announcing new members. */
private const val disableAutoDeleteServiceMessages = "captcha_auto_delete_events_off"

/** Admin command to challenge users to match slot machine reels. */
private const val enableSlotMachineCaptcha = "captcha_use_slot_machine"
/** Admin command to select the single-button challenge. */
private const val enableSimpleCaptcha = "captcha_use_simple"
/** Admin command to select the arithmetic challenge. */
private const val enableExpressionCaptcha = "captcha_use_expression"
/** Admin command to suspend checks while retaining the chat settings. */
private const val disableCaptcha = "disable_captcha"
/** Admin command to start checking newcomers with the configured provider. */
private const val enableCaptcha = "enable_captcha"

/** Matches both commands that control bans after a failed challenge. */
private val enableDisableKickOnUnsuccess = Regex(pattern = "captcha_(enable|disable)_kick")
/** Admin command to ban new members who fail the challenge. */
private const val enableKickOnUnsuccess = "captcha_enable_kick"
/** Admin command to leave members restricted after a failed challenge. */
private const val disableKickOnUnsuccess = "captcha_disable_kick"
/** Admin command to check the CAS ban list before issuing challenges. */
private const val enableCAS = "captcha_enable_cas"
/** Admin command to skip the CAS ban check. */
private const val disableCAS = "captcha_disable_cas"

/** Identifies provider selection commands both in the trigger and in the parsed message. */
private val changeCaptchaMethodCommandRegex = Regex(
    pattern = "captcha_use_((slot_machine)|(simple)|(expression))",
)

/** Verifies newcomers at the join request stage or after they enter a group, as configured per chat. */
@Serializable
class CaptchaBotPlugin : Plugin {

    /** Registers the repositories, CAS client, admin commands and inline settings menu. */
    override fun Module.setupDI(config: JsonObject) {
        single {
            CaptchaChatsSettingsRepo(database = database)
        }

        single(qualifier = named(name = uuid4().toString())) {
            BotCommandFullInfo(
                key = CommandsKeeperKey(scope = BotCommandScope.AllChatAdministrators),
                command = BotCommand(
                    command = enableAutoDeleteCommands,
                    description = "Enable auto removing of commands addressed to captcha plugin",
                ),
            )
        }
        single(qualifier = named(name = uuid4().toString())) {
            BotCommandFullInfo(
                key = CommandsKeeperKey(scope = BotCommandScope.AllChatAdministrators),
                command = BotCommand(
                    command = disableAutoDeleteCommands,
                    description = "Disable auto removing of commands addressed to captcha plugin",
                ),
            )
        }
        single(qualifier = named(name = uuid4().toString())) {
            BotCommandFullInfo(
                key = CommandsKeeperKey(scope = BotCommandScope.AllChatAdministrators),
                command = BotCommand(
                    command = enableAutoDeleteServiceMessages,
                    description = "Enable auto removing of users joined messages",
                ),
            )
        }
        single(qualifier = named(name = uuid4().toString())) {
            BotCommandFullInfo(
                key = CommandsKeeperKey(scope = BotCommandScope.AllChatAdministrators),
                command = BotCommand(
                    command = disableAutoDeleteServiceMessages,
                    description = "Disable auto removing of users joined messages",
                ),
            )
        }
        single(qualifier = named(name = uuid4().toString())) {
            BotCommandFullInfo(
                key = CommandsKeeperKey(scope = BotCommandScope.AllChatAdministrators),
                command = BotCommand(
                    command = enableSlotMachineCaptcha,
                    description = "Change captcha method to slot machine",
                ),
            )
        }
        single(qualifier = named(name = uuid4().toString())) {
            BotCommandFullInfo(
                key = CommandsKeeperKey(scope = BotCommandScope.AllChatAdministrators),
                command = BotCommand(
                    command = enableSimpleCaptcha,
                    description = "Change captcha method to simple button",
                ),
            )
        }
        single(qualifier = named(name = uuid4().toString())) {
            BotCommandFullInfo(
                key = CommandsKeeperKey(scope = BotCommandScope.AllChatAdministrators),
                command = BotCommand(
                    command = disableCaptcha,
                    description = "Disable captcha for chat",
                ),
            )
        }
        single(qualifier = named(name = uuid4().toString())) {
            BotCommandFullInfo(
                key = CommandsKeeperKey(scope = BotCommandScope.AllChatAdministrators),
                command = BotCommand(
                    command = enableCaptcha,
                    description = "Enable captcha for chat",
                ),
            )
        }
        single(qualifier = named(name = uuid4().toString())) {
            BotCommandFullInfo(
                key = CommandsKeeperKey(scope = BotCommandScope.AllChatAdministrators),
                command = BotCommand(
                    command = enableExpressionCaptcha,
                    description = "Change captcha method to expressions",
                ),
            )
        }
        single(qualifier = named(name = uuid4().toString())) {
            BotCommandFullInfo(
                key = CommandsKeeperKey(scope = BotCommandScope.AllChatAdministrators),
                command = BotCommand(
                    command = enableKickOnUnsuccess,
                    description = "Not solved captcha users will be kicked from the chat",
                ),
            )
        }
        single(qualifier = named(name = uuid4().toString())) {
            BotCommandFullInfo(
                key = CommandsKeeperKey(scope = BotCommandScope.AllChatAdministrators),
                command = BotCommand(
                    command = disableKickOnUnsuccess,
                    description = "Not solved captcha users will NOT be kicked from the chat",
                ),
            )
        }
        single(qualifier = named(name = uuid4().toString())) {
            BotCommandFullInfo(
                key = CommandsKeeperKey(scope = BotCommandScope.AllChatAdministrators),
                command = BotCommand(
                    command = enableCAS,
                    description = "Users banned in CAS will fail captcha automatically",
                ),
            )
        }
        single(qualifier = named(name = uuid4().toString())) {
            BotCommandFullInfo(
                key = CommandsKeeperKey(scope = BotCommandScope.AllChatAdministrators),
                command = BotCommand(
                    command = disableCAS,
                    description = "Users banned in CAS will NOT fail captcha automatically",
                ),
            )
        }
        single {
            KtorCASChecker(
                httpClient = HttpClient(),
                json = get(),
            )
        } binds arrayOf(
            CASChecker::class,
        )

        single {
            UsersPassInfoRepo(database = get())
        }

        single {
            InlineSettings(
                backDrawer = get(),
                chatsSettingsRepo = get(),
                stringFormat = get(),
                database = get(),
            )
        }
        singleWithRandomQualifier<InlineButtonsDrawer> {
            get<InlineSettings>()
        }
    }

    /** Handles joins and installs settings commands when the bot can verify administrators. */
    override suspend fun BehaviourContext.setupBotPlugin(koin: Koin) {
        val repo: CaptchaChatsSettingsRepo by koin.inject()
        val adminsAPI = koin.getOrNull<AdminsCacheAPI>()
        val casChecker = koin.get<CASChecker>()
        val usersPassInfoRepo = koin.get<UsersPassInfoRepo>()

        suspend fun Chat.settings() = repo.getById(id = id) ?: repo.create(ChatSettings(chatId = id)).first()

        suspend fun doCaptcha(
            msg: ChatMessage?,
            chat: GroupChat,
            users: List<User>,
            joinRequest: Boolean
        ) {
            val defaultChatPermissions = LeftRestrictionsChatPermissions
            val settings = chat.settings()
            if (!settings.enabled) return

            runCatching {
                if (settings.autoRemoveEvents && msg != null) {
                    deleteMessage(message = msg)
                }
            }
            var newUsers = users

            if (!joinRequest) {
                newUsers.forEach { user ->
                    restrictChatMember(
                        chat = chat,
                        user = user,
                        permissions = RestrictionsChatPermissions,
                    )
                }
            }

            newUsers = if (settings.casEnabled) {
                newUsers.filterNot { user ->
                    casChecker.isBanned(userId = user.id).also { isBanned ->
                        runCatchingLogging {
                            if (isBanned) {
                                val entities = buildEntities {
                                    +"User " + mention(user = user) + " is banned in " + link(
                                        text = "CAS System",
                                        url = "https://cas.chat/query?u=${user.id.chatId}",
                                    )
                                }

                                msg?.let {
                                    reply(
                                        to = it,
                                        entities = entities,
                                    )
                                } ?: send(
                                    chat = chat,
                                    entities = entities,
                                )

                                when {
                                    joinRequest -> runCatchingLogging {
                                        declineChatJoinRequest(
                                            chatId = chat.id,
                                            userId = user.id,
                                        )
                                    }
                                    settings.kickOnUnsuccess -> banChatMember(
                                        chatId = chat.id,
                                        user = user,
                                    )
                                }
                            }
                        }
                    }
                }
            } else {
                newUsers
            }

            newUsers = if (settings.autoPassKnown) {
                newUsers.filterNot { user ->
                    usersPassInfoRepo.havePassedChats(
                        userId = user.id,
                        minComplexity = settings.captchaProvider.complexity,
                    ).also {
                        if (it) {
                            runCatchingLogging {
                                val entities = buildEntities {
                                    +"User " + mention(user = user) + " has passed captcha earlier. Captcha has been cancelled"
                                }

                                msg?.let {
                                    reply(
                                        to = it,
                                        entities = entities,
                                    )
                                } ?: send(
                                    chat = chat,
                                    entities = entities,
                                )

                                when {
                                    joinRequest -> runCatchingLogging {
                                        approveChatJoinRequest(
                                            chatId = chat.id,
                                            userId = user.id,
                                        )
                                    }
                                    else -> restrictChatMember(
                                        chatId = chat.id,
                                        user = user,
                                        permissions = defaultChatPermissions,
                                    )
                                }
                            }
                        }
                    }
                }
            } else {
                newUsers
            }

            with (receiver = settings.captchaProvider) {
                doAction(
                    eventDateTime = msg?.date ?: DateTime.now(),
                    chat = chat,
                    newUsers = newUsers,
                    leftRestrictionsPermissions = defaultChatPermissions,
                    adminsApi = adminsAPI,
                    kickOnUnsuccess = settings.kickOnUnsuccess,
                    joinRequest = joinRequest,
                    usersPassInfoRepo = usersPassInfoRepo,
                )
            }
        }

        onChatJoinRequest(
            initialFilter = {
                it.chat is GroupChat
            },
        ) { msg ->
            val settings = msg.chat.settings()
            if (settings.reactOnJoinRequest) {
                doCaptcha(
                    msg = null,
                    chat = msg.chat.groupChatOrNull() ?: return@onChatJoinRequest,
                    users = listOf(element = msg.user),
                    joinRequest = true,
                )
            }
        }
        onNewChatMembers(
            initialFilter = {
                it.chat is GroupChat
            },
        ) { msg ->
            val settings = msg.chat.settings()
            if (!settings.reactOnJoinRequest) {
                doCaptcha(
                    msg = msg,
                    chat = msg.chat.groupChatOrNull() ?: return@onNewChatMembers,
                    users = msg.chatEvent.members,
                    joinRequest = false,
                )
            }
        }

        if (adminsAPI != null) {
            onCommand(commandRegex = changeCaptchaMethodCommandRegex) {
                it.doAfterVerification(adminsCacheAPI = adminsAPI) {
                    val settings = it.chat.settings()
                    if (settings.autoRemoveCommands) {
                        runCatching {
                            deleteMessage(message = it)
                        }
                    }
                    val commands = it.parseCommandsWithArgs()
                    val changeCommand = commands.keys.first {
                        println(message = it)
                        changeCaptchaMethodCommandRegex.matches(input = it)
                    }
                    println(message = changeCommand)
                    val captcha = when {
                        changeCommand.startsWith(prefix = enableSimpleCaptcha) -> SimpleCaptchaProvider()
                        changeCommand.startsWith(prefix = enableExpressionCaptcha) -> ExpressionCaptchaProvider()
                        changeCommand.startsWith(prefix = enableSlotMachineCaptcha) -> SlotMachineCaptchaProvider()
                        else -> return@doAfterVerification
                    }
                    val newSettings = settings.copy(captchaProvider = captcha)
                    if (repo.contains(id = it.chat.id)) {
                        repo.update(
                            id = it.chat.id,
                            value = newSettings,
                        )
                    } else {
                        repo.create(newSettings)
                    }
                    sendMessage(
                        chat = it.chat,
                        text = "Settings updated",
                    ).also { sent ->
                        delay(timeMillis = 5000L)

                        if (settings.autoRemoveCommands) {
                            deleteMessage(message = sent)
                        }
                    }
                }
            }

            onCommand(
                command = enableAutoDeleteCommands,
                requireOnlyCommandInMessage = false,
            ) { message ->
                message.doAfterVerification(adminsCacheAPI = adminsAPI) {
                    val settings = message.chat.settings()

                    repo.update(
                        id = message.chat.id,
                        value = settings.copy(autoRemoveCommands = true),
                    )

                    deleteMessage(message = message)
                }
            }
            onCommand(
                command = disableAutoDeleteCommands,
                requireOnlyCommandInMessage = false,
            ) { message ->
                message.doAfterVerification(adminsCacheAPI = adminsAPI) {
                    val settings = message.chat.settings()

                    repo.update(
                        id = message.chat.id,
                        value = settings.copy(autoRemoveCommands = false),
                    )
                }
            }

            onCommand(command = disableCaptcha) { message ->
                message.doAfterVerification(adminsCacheAPI = adminsAPI) {
                    val settings = message.chat.settings()

                    repo.update(
                        id = message.chat.id,
                        value = settings.copy(enabled = false),
                    )

                    reply(
                        to = message,
                        text = "Captcha has been disabled",
                    )

                    if (settings.autoRemoveCommands) {
                        deleteMessage(message = message)
                    }
                }
            }

            onCommand(command = enableCaptcha) { message ->
                message.doAfterVerification(adminsCacheAPI = adminsAPI) {
                    val settings = message.chat.settings()

                    repo.update(
                        id = message.chat.id,
                        value = settings.copy(enabled = true),
                    )

                    reply(
                        to = message,
                        text = "Captcha has been enabled",
                    )

                    if (settings.autoRemoveCommands) {
                        deleteMessage(message = message)
                    }
                }
            }

            onCommand(command = enableAutoDeleteServiceMessages) { message ->
                message.doAfterVerification(adminsCacheAPI = adminsAPI) {
                    val settings = message.chat.settings()

                    repo.update(
                        id = message.chat.id,
                        value = settings.copy(autoRemoveEvents = true),
                    )

                    reply(
                        to = message,
                        text = "Ok, user joined service messages will be deleted",
                    )

                    if (settings.autoRemoveCommands) {
                        deleteMessage(message = message)
                    }
                }
            }

            onCommand(command = disableAutoDeleteServiceMessages) { message ->
                message.doAfterVerification(adminsCacheAPI = adminsAPI) {
                    val settings = message.chat.settings()

                    repo.update(
                        id = message.chat.id,
                        value = settings.copy(autoRemoveEvents = false),
                    )

                    reply(
                        to = message,
                        text = "Ok, user joined service messages will not be deleted",
                    )

                    if (settings.autoRemoveCommands) {
                        deleteMessage(message = message)
                    }
                }
            }

            onCommand(command = enableKickOnUnsuccess) { message ->
                message.doAfterVerification(adminsCacheAPI = adminsAPI) {
                    val settings = message.chat.settings()

                    repo.update(
                        id = message.chat.id,
                        value = settings.copy(kickOnUnsuccess = true),
                    )

                    reply(
                        to = message,
                        text = "Ok, new users didn't pass captcha will be kicked",
                    ).apply {
                        launchLoggingDropExceptions {
                            delay(timeMillis = 5000L)
                            delete(message = this@apply)
                        }
                    }

                    if (settings.autoRemoveCommands) {
                        deleteMessage(message = message)
                    }
                }
            }

            onCommand(command = disableKickOnUnsuccess) { message ->
                message.doAfterVerification(adminsCacheAPI = adminsAPI) {
                    val settings = message.chat.settings()

                    repo.update(
                        id = message.chat.id,
                        value = settings.copy(kickOnUnsuccess = false),
                    )

                    reply(
                        to = message,
                        text = "Ok, new users didn't passed captcha will NOT be kicked",
                    ).apply {
                        launchLoggingDropExceptions {
                            delay(timeMillis = 5000L)
                            delete(message = this@apply)
                        }
                    }

                    if (settings.autoRemoveCommands) {
                        deleteMessage(message = message)
                    }
                }
            }

            onCommand(command = enableCAS) { message ->
                message.doAfterVerification(adminsCacheAPI = adminsAPI) {
                    val settings = message.chat.settings()

                    repo.update(
                        id = message.chat.id,
                        value = settings.copy(casEnabled = true),
                    )

                    reply(
                        to = message,
                        text = "Ok, CAS banned user will automatically fail captcha",
                    ).apply {
                        launchLoggingDropExceptions {
                            delay(timeMillis = 5000L)
                            delete(message = this@apply)
                        }
                    }

                    if (settings.autoRemoveCommands) {
                        deleteMessage(message = message)
                    }
                }
            }

            onCommand(command = disableCAS) { message ->
                message.doAfterVerification(adminsCacheAPI = adminsAPI) {
                    val settings = message.chat.settings()

                    repo.update(
                        id = message.chat.id,
                        value = settings.copy(casEnabled = false),
                    )

                    reply(
                        to = message,
                        text = "Ok, CAS banned user will NOT automatically fail captcha",
                    ).apply {
                        launchLoggingDropExceptions {
                            delay(timeMillis = 5000L)
                            delete(message = this@apply)
                        }
                    }

                    if (settings.autoRemoveCommands) {
                        deleteMessage(message = message)
                    }
                }
            }
        }
    }
}
