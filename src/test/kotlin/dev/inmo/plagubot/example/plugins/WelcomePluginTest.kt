package dev.inmo.plagubot.example.plugins

import dev.inmo.plagubot.example.plugins.welcome.WelcomePlugin
import dev.inmo.plagubot.example.plugins.welcome.db.WelcomeTable
import dev.inmo.plagubot.example.plugins.welcome.model.ChatSettings
import dev.inmo.plagubot.example.plugins.welcome.model.sendWelcome
import dev.inmo.tgbotapi.bot.exceptions.newRequestException
import dev.inmo.tgbotapi.requests.ForwardMessage
import dev.inmo.tgbotapi.requests.answers.AnswerCallbackQuery
import dev.inmo.tgbotapi.requests.edit.text.EditChatMessageText
import dev.inmo.tgbotapi.requests.send.CopyMessage
import dev.inmo.tgbotapi.requests.send.SendTextMessage
import dev.inmo.tgbotapi.types.MessageId
import dev.inmo.tgbotapi.types.Response
import dev.inmo.tgbotapi.types.toChatId
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Verifies the group greeting and the administrator's private configuration dialogue. */
class WelcomePluginTest {
    /** Source and destination used when exercising the message copy path. */
    private val settings = ChatSettings(
        targetChatId = groupId,
        sourceChatId = adminId,
        sourceMessageId = MessageId(long = 42),
    )

    /** Only a configured group gets a copy, addressed as a reply to the arrival notification. */
    @Test
    fun joinCopiesConfiguredMessage() = pluginTest(plugin = WelcomePlugin()) {
        join()
        assertTrue(actual = bot.requests.isEmpty())

        koin.get<WelcomeTable>().set(chatSettings = settings)
        val arrival = join()
        val copy = assertIs<CopyMessage>(value = bot.requests.single())
        assertEquals(
            expected = settings.targetChatId,
            actual = copy.toChatId,
        )
        assertEquals(
            expected = settings.sourceChatId,
            actual = copy.fromChatId,
        )
        assertEquals(
            expected = settings.sourceMessageId,
            actual = copy.messageId,
        )
        assertEquals(
            expected = arrival,
            actual = copy.replyParameters?.messageId,
        )
        assertEquals(
            expected = true,
            actual = copy.replyParameters?.allowSendingWithoutReply,
        )
    }

    /** Converts a simulated Bot API error using the same exception factory as the Telegram client. */
    private fun copyFailure(description: String = "Bad Request: message to copy not found") = Response(
        errorCode = 400,
        description = description,
    ).let {
        newRequestException(
            response = it,
            plainAnswer = Json.encodeToString(value = it),
        )
    }

    /** Without a cache chat, a failed copy returns no message ID. */
    @Test
    fun missingSourceWithoutCacheReturnsNull() = runTest {
        val bot = RecordingBot()
        bot.nextCopyFailure = copyFailure()
        val result = settings.sendWelcome(
            bot = bot,
            recacheChatId = null,
        )
        assertNull(actual = result)
        assertIs<CopyMessage>(value = bot.requests.single())
    }

    /** Only a missing source warrants forwarding the administrator's message to another chat. */
    @Test
    fun unrelatedCopyErrorDoesNotForward() = runTest {
        val bot = RecordingBot()
        bot.nextCopyFailure = copyFailure(description = "Bad Request: chat not found")
        val result = settings.sendWelcome(
            bot = bot,
            recacheChatId = (-1002L).toChatId(),
        )
        assertNull(actual = result)
        assertIs<CopyMessage>(value = bot.requests.single())
    }

    /** On a missing source, forward the original once and copy the forwarded message as a reply. */
    @Test
    fun missingSourceRetriesFromConfiguredCacheChat() = pluginTest(
        plugin = WelcomePlugin(),
        config = Json.decodeFromString(string = """{"welcome":{"recacheChatId":-1002}}"""),
    ) {
        koin.get<WelcomeTable>().set(chatSettings = settings)
        bot.nextCopyFailure = copyFailure()
        val arrival = join()
        val cache = (-1002L).toChatId()

        assertEquals(
            expected = 3,
            actual = bot.requests.size,
        )
        val original = assertIs<CopyMessage>(value = bot.requests.first())
        assertEquals(
            expected = ForwardMessage(
                fromChatId = settings.sourceChatId,
                toChatId = cache,
                messageId = settings.sourceMessageId,
            ),
            actual = bot.requests[1],
        )
        val retry = assertIs<CopyMessage>(value = bot.requests.last())
        assertEquals(
            expected = cache,
            actual = retry.fromChatId,
        )
        assertEquals(
            expected = MessageId(long = 1000),
            actual = retry.messageId,
        )
        assertEquals(
            expected = groupId,
            actual = retry.toChatId,
        )
        assertEquals(
            expected = arrival,
            actual = retry.replyParameters?.messageId,
        )
        assertEquals(
            expected = original.replyParameters,
            actual = retry.replyParameters,
        )
    }

    /** Only an administrator receives the setup prompt, and the prompt is private. */
    @Test
    fun onlyAdminsReceivePrivateSetupPrompt() = pluginTest(plugin = WelcomePlugin()) {
        command(
            text = "/welcome",
            sender = memberId,
        )
        assertTrue(actual = bot.requests.isEmpty())

        command(text = "/welcome")
        val prompt = assertIs<SendTextMessage>(value = bot.requests.single())
        assertEquals(
            expected = adminId,
            actual = prompt.chatId,
        )
    }

    /** The administrator supplies the new welcome in the same private chat as the prompt. */
    @Test
    fun privateResponseSavesWelcome() = pluginTest(plugin = WelcomePlugin()) {
        command(text = "/welcome")
        privateReply(sender = memberId)
        assertNull(actual = koin.get<WelcomeTable>().get(chatId = groupId))

        val response = privateReply()
        assertEquals(
            expected = ChatSettings(
                targetChatId = groupId,
                sourceChatId = adminId,
                sourceMessageId = response,
            ),
            actual = koin.get<WelcomeTable>().get(chatId = groupId),
        )
    }

    /** Cancelling preserves the greeting. Unsetting it suppresses subsequent welcome copies. */
    @Test
    fun administratorCanCancelOrUnsetWelcome() = pluginTest(plugin = WelcomePlugin()) {
        val table = koin.get<WelcomeTable>()
        table.set(chatSettings = settings)
        command(text = "/welcome")
        press(
            data = "cancel",
            sender = adminId,
        )
        assertIs<AnswerCallbackQuery>(value = bot.requests.last())
        privateReply()
        assertEquals(
            expected = settings,
            actual = table.get(chatId = groupId),
        )

        command(text = "/welcome")
        press(
            data = "unset",
            sender = adminId,
        )
        assertIs<AnswerCallbackQuery>(value = bot.requests.last())
        assertNull(actual = table.get(chatId = groupId))
        join()
        assertTrue(actual = bot.requests.filterIsInstance<CopyMessage>().isEmpty())
    }

    /** The current timer closes the prompt when the administrator still has rights. */
    @Test
    fun recheckClosesPromptWithRetainedRights() = pluginTest(plugin = WelcomePlugin()) {
        command(text = "/welcome")
        elapse(milliseconds = 60_000)

        assertContains(
            charSequence = requireNotNull(value = bot.requests.filterIsInstance<EditChatMessageText>().single().text),
            other = "not admin",
        )
        privateReply()
        assertNull(actual = koin.get<WelcomeTable>().get(chatId = groupId))
    }

    /** The current recheck leaves the private conversation active after a loss of privileges. */
    @Test
    fun recheckLeavesPromptOpenWithRevokedRights() = pluginTest(plugin = WelcomePlugin()) {
        command(text = "/welcome")
        adminHasRights = false
        elapse(milliseconds = 60_000)

        assertIs<SendTextMessage>(value = bot.requests.single())
        val response = privateReply()
        assertEquals(
            expected = response,
            actual = koin.get<WelcomeTable>().get(chatId = groupId)?.sourceMessageId,
        )
    }
}
