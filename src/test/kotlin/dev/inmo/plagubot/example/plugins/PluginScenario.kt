package dev.inmo.plagubot.example.plugins

import dev.inmo.plagubot.Plugin
import dev.inmo.plagubot.example.CustomPlugin
import dev.inmo.plagubot.example.plugins.captcha.cas.CASChecker
import dev.inmo.plagubot.plugins.inline.buttons.InlineButtonsPlugin
import dev.inmo.tgbotapi.extensions.behaviour_builder.DefaultBehaviourContext
import dev.inmo.tgbotapi.libraries.cache.admins.AdminsCacheAPI
import dev.inmo.tgbotapi.libraries.cache.admins.AdminsCacheSettingsAPI
import dev.inmo.tgbotapi.libraries.cache.admins.isAdmin
import dev.inmo.tgbotapi.types.IdChatIdentifier
import dev.inmo.tgbotapi.types.MessageId
import dev.inmo.tgbotapi.types.UserId
import dev.inmo.tgbotapi.types.chat.CommonUser
import dev.inmo.tgbotapi.types.chat.member.AdministratorChatMemberImpl
import dev.inmo.tgbotapi.types.message.abstracts.GroupContentMessage
import dev.inmo.tgbotapi.types.toChatId
import dev.inmo.tgbotapi.types.update.abstracts.UnknownUpdate
import dev.inmo.tgbotapi.types.update.abstracts.UpdateDeserializationStrategy
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.jetbrains.exposed.v1.jdbc.Database
import org.koin.core.Koin
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.koinApplication
import org.koin.dsl.module

/** Group shared by the incoming fixtures and the plugin repositories. */
internal val groupId = (-1001L).toChatId()

/** Initial administrator of the test group. */
internal val adminId = 101L.toChatId()

/** Member targeted by moderation and verification scenarios. */
internal val memberId = 102L.toChatId()

/** Telegram's representation of a group for incoming messages and join requests. */
private val group = """{"id":${groupId.chatId.long},"type":"group","title":"Group"}"""

/** Builds a Telegram sender with a stable identity across updates. */
private fun user(id: UserId) = """{"id":${id.chatId.long},"is_bot":false,"first_name":"User${id.chatId.long}"}"""

/**
 * Runs the real plugin's update handlers with a local bot, administrator list and CAS lookup.
 *
 * @param scope Owns the background collectors and the virtual clock for this scenario.
 */
internal class PluginScenario(private val scope: TestScope) {
    /** Telegram calls made during this scenario. */
    val bot = RecordingBot()

    /** The same context receives every update in the conversation. */
    private val context = DefaultBehaviourContext(
        bot = bot,
        scope = scope.backgroundScope,
    )

    /** Set to false to simulate a loss of privileges between two events. */
    var adminHasRights = true

    /** Emulates the cached list used by the actual permission checks. */
    private val admins = object : AdminsCacheAPI {
        /** The test administrator has rights only in the scenario group. */
        override suspend fun getChatAdmins(chatId: IdChatIdentifier) = if (adminHasRights && chatId == groupId) {
            listOf(
                element = AdministratorChatMemberImpl(
                    user = CommonUser(
                        id = adminId,
                        firstName = "Admin",
                    ),
                ),
            )
        } else {
            emptyList()
        }

        /** Uses the cache library's normal sender check against the simulated list. */
        override suspend fun sentByAdmin(groupContentMessage: GroupContentMessage<*>) =
            isAdmin(message = groupContentMessage)

        /** No plugin in these scenarios configures the cache itself. */
        override suspend fun settings(): AdminsCacheSettingsAPI = error(message = "No remote cache in tests")
    }

    /** Accounts returned as banned by the local CAS lookup. */
    val casBans = mutableSetOf<UserId>()

    /** Isolated container holding the plugin's real repositories and configuration. */
    lateinit var koin: Koin
        private set

    /** Registers the plugin and drains startup subscriptions before delivering the first update. */
    suspend fun run(
        plugin: Plugin,
        database: Database,
        config: JsonObject,
        block: suspend PluginScenario.() -> Unit,
    ) {
        val app = koinApplication {
            modules(
                module {
                    single {
                        database
                    }
                    single {
                        config
                    }
                    single<Json> {
                        Json
                    }
                    single<AdminsCacheAPI> {
                        admins
                    }
                    single {
                        InlineButtonsPlugin()
                    }
                    with(receiver = plugin) {
                        setupDI(config = config)
                    }
                    single<CASChecker> {
                        object : CASChecker {
                            /** Looks up the current simulated ban list without contacting CAS. */
                            override suspend fun isBanned(userId: UserId) = userId in casBans
                        }
                    }
                },
            )
        }

        // CustomPlugin injects the startup flags through KoinComponent's global context.
        if (plugin is CustomPlugin) {
            startKoin(koinApplication = app)
        }
        try {
            koin = app.koin
            with(receiver = plugin) {
                context.setupBotPlugin(koin = koin)
            }
            scope.testScheduler.runCurrent()
            block()
        } finally {
            if (plugin is CustomPlugin) {
                stopKoin()
            } else {
                app.close()
            }
        }
    }

    /** Update IDs must be unique for the behaviour builder to deliver follow-up events. */
    private var sequence = 0L

    /** Decodes a Bot API update and lets pending handlers run without advancing time. */
    private suspend fun deliver(payload: String) {
        val update = Json.decodeFromString(
            deserializer = UpdateDeserializationStrategy,
            string = """{"update_id":${++sequence},$payload}""",
        )
        if (update is UnknownUpdate) {
            throw AssertionError(
                "Invalid test update",
                update.throwable,
            )
        }

        context.asUpdateReceiver(update)
        scope.testScheduler.runCurrent()
    }

    /** Sends a group command with a Telegram command entity and an optional reply target. */
    suspend fun command(
        text: String,
        sender: UserId = adminId,
        replyTo: UserId? = null,
    ) {
        val length = text.substringBefore(delimiter = ' ').length
        val reply = replyTo?.let {
            ""","reply_to_message":{"message_id":50,"chat":$group,"date":1700000000,"from":${user(id = it)},"text":"hello"}"""
        }.orEmpty()

        deliver(
            payload = """"message":{"message_id":${sequence + 1},"date":1700000000,"chat":$group,
                "from":${user(id = sender)},"text":${Json.encodeToString(value = text)},
                "entities":[{"type":"bot_command","offset":0,"length":$length}]$reply}""",
        )
    }

    /** Sends a welcome message from the given user's direct chat and returns its message ID. */
    suspend fun privateReply(sender: UserId = adminId): MessageId {
        deliver(
            payload = """"message":{"message_id":${sequence + 1},"date":1700000000,
                "chat":{"id":${sender.chatId.long},"type":"private","first_name":"User"},
                "from":${user(id = sender)},"text":"Welcome to the group!"}""",
        )
        return MessageId(long = sequence)
    }

    /** Emits a member's arrival in the group and returns the service message ID. */
    suspend fun join(): MessageId {
        deliver(
            payload = """"message":{"message_id":${sequence + 1},"date":1700000000,"chat":$group,
                "from":${user(id = memberId)},"new_chat_members":[${user(id = memberId)}]}""",
        )
        return MessageId(long = sequence)
    }

    /** Emits a pending application for the same group and member. */
    suspend fun requestJoin() {
        deliver(
            payload = """"chat_join_request":{"chat":$group,"from":${user(id = memberId)},
                "date":1700000000,"user_chat_id":${memberId.chatId.long}}""",
        )
    }

    /** The actor and the affected member are different accounts in a chat_member update. */
    suspend fun kickMember() {
        deliver(
            payload = """"chat_member":{"chat":$group,"from":${user(id = adminId)},"date":1700000000,
                "old_chat_member":{"user":${user(id = memberId)},"status":"member"},
                "new_chat_member":{"user":${user(id = memberId)},"status":"kicked","until_date":0}}""",
        )
    }

    /** Presses a button on the last message sent by the bot. */
    suspend fun press(
        data: String,
        sender: UserId = memberId,
    ) {
        deliver(
            payload = """"callback_query":{"id":"query$sequence","from":${user(id = sender)},"chat_instance":"test",
                "message":${bot.lastMessage},"data":${Json.encodeToString(value = data)}}""",
        )
    }

    /** Runs all tasks due through the requested virtual deadline, including tasks at the boundary. */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun elapse(milliseconds: Long) {
        scope.testScheduler.advanceTimeBy(delayTimeMillis = milliseconds)
        scope.testScheduler.runCurrent()
    }
}

/** Creates a fresh SQLite database and cancels the plugin's subscriptions at the end of the test. */
internal fun pluginTest(
    plugin: Plugin,
    config: JsonObject = JsonObject(content = emptyMap()),
    block: suspend PluginScenario.() -> Unit,
) = runTest {
    withTestDatabase { database ->
        PluginScenario(scope = this).run(
            plugin = plugin,
            database = database,
            config = config,
            block = block,
        )
    }
}
