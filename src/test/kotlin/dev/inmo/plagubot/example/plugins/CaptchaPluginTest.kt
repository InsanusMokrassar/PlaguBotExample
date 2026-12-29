package dev.inmo.plagubot.example.plugins

import dev.inmo.micro_utils.repos.add
import dev.inmo.micro_utils.repos.create
import dev.inmo.plagubot.example.plugins.captcha.CaptchaBotPlugin
import dev.inmo.plagubot.example.plugins.captcha.db.CaptchaChatsSettingsRepo
import dev.inmo.plagubot.example.plugins.captcha.db.UsersPassInfoRepo
import dev.inmo.plagubot.example.plugins.captcha.provider.CaptchaProvider.ExpressionCaptchaProvider
import dev.inmo.plagubot.example.plugins.captcha.provider.CaptchaProvider.SimpleCaptchaProvider
import dev.inmo.plagubot.example.plugins.captcha.provider.CaptchaProvider.SlotMachineCaptchaProvider
import dev.inmo.plagubot.example.plugins.captcha.provider.Complexity
import dev.inmo.plagubot.example.plugins.captcha.settings.ChatSettings
import dev.inmo.tgbotapi.requests.DeleteMessage
import dev.inmo.tgbotapi.requests.answers.AnswerCallbackQuery
import dev.inmo.tgbotapi.requests.chat.invite_links.ApproveChatJoinRequest
import dev.inmo.tgbotapi.requests.chat.invite_links.DeclineChatJoinRequest
import dev.inmo.tgbotapi.requests.chat.members.BanChatMember
import dev.inmo.tgbotapi.requests.chat.members.RestrictChatMember
import dev.inmo.tgbotapi.requests.edit.text.EditChatMessageText
import dev.inmo.tgbotapi.requests.send.SendTextMessage
import dev.inmo.tgbotapi.types.buttons.InlineKeyboardButtons.CallbackDataInlineKeyboardButton
import dev.inmo.tgbotapi.types.buttons.InlineKeyboardMarkup
import dev.inmo.tgbotapi.types.chat.LeftRestrictionsChatPermissions
import dev.inmo.tgbotapi.types.chat.RestrictionsChatPermissions
import dev.inmo.tgbotapi.types.toChatId
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Drives command, join and callback handlers with the real captcha repositories. */
class CaptchaPluginTest {
    /** Policy repository used by the installed handlers. */
    private val PluginScenario.settings: CaptchaChatsSettingsRepo
        get() = koin.get()

    /** History shared between groups for the known-user check. */
    private val PluginScenario.history: UsersPassInfoRepo
        get() = koin.get()

    /** Reads the generated token from the real button so the callback matches this challenge. */
    private fun SendTextMessage.confirmation(): String {
        val keyboard = assertIs<InlineKeyboardMarkup>(value = replyMarkup)
        return assertIs<CallbackDataInlineKeyboardButton>(value = keyboard.keyboard.first().single()).callbackData
    }

    /** A first join creates a disabled policy. Only administrators can change it. */
    @Test
    fun captchaIsOptInAndAdminControlled() = pluginTest(plugin = CaptchaBotPlugin()) {
        join()
        command(
            text = "/enable_captcha",
            sender = memberId,
        )
        assertTrue(actual = bot.requests.isEmpty())
        assertEquals(
            expected = ChatSettings(chatId = groupId),
            actual = settings.getById(id = groupId),
        )

        command(text = "/enable_captcha")
        command(text = "/captcha_use_expression")
        val enabled = requireNotNull(value = settings.getById(id = groupId))
        assertTrue(actual = enabled.enabled)
        assertIs<ExpressionCaptchaProvider>(value = enabled.captchaProvider)

        command(text = "/disable_captcha")
        assertEquals(
            expected = enabled.copy(enabled = false),
            actual = settings.getById(id = groupId),
        )
    }

    /** A different account cannot solve the new member's challenge. A valid press restores permissions. */
    @Test
    fun onlyChallengedMemberCanConfirm() = pluginTest(plugin = CaptchaBotPlugin()) {
        settings.create(
            ChatSettings(
                chatId = groupId,
                enabled = true,
            ),
        )
        join()

        val restrictions = bot.requests.filterIsInstance<RestrictChatMember>().single()
        assertEquals(
            expected = memberId,
            actual = restrictions.userId,
        )
        assertEquals(
            expected = RestrictionsChatPermissions,
            actual = restrictions.permissions,
        )
        val token = bot.requests.filterIsInstance<SendTextMessage>().single().confirmation()
        press(
            data = token,
            sender = adminId,
        )
        assertFalse(actual = history.havePassedChats(userId = memberId))
        assertIs<AnswerCallbackQuery>(value = bot.requests.last())

        press(data = token)
        assertTrue(actual = history.havePassedChats(userId = memberId))
        assertEquals(
            expected = LeftRestrictionsChatPermissions,
            actual = bot.requests.filterIsInstance<RestrictChatMember>().last().permissions,
        )
        assertIs<DeleteMessage>(value = bot.requests.last())
    }

    /** A wrong reel leaves the expected sequence intact. All three symbols must be selected in order. */
    @Test
    fun slotMachineRequiresThreeMatchingReels() = pluginTest(plugin = CaptchaBotPlugin()) {
        settings.create(
            ChatSettings(
                chatId = groupId,
                enabled = true,
                captchaProvider = SlotMachineCaptchaProvider(),
            ),
        )
        join()
        press(data = "7")
        assertIs<AnswerCallbackQuery>(value = bot.requests.last())
        press(data = "🍒")
        press(data = "🍋")
        assertTrue(actual = history.getAll(k = memberId).isEmpty())

        press(data = "7")
        assertContains(
            charSequence = requireNotNull(value = bot.requests.filterIsInstance<EditChatMessageText>().last().text),
            other = "🍒🍋7",
        )
        assertTrue(
            actual = history.havePassedChats(
                userId = memberId,
                minComplexity = Complexity.Medium,
            ),
        )
    }

    /** Solves a two-operand prompt independently of the plugin's expression generator. */
    private fun SendTextMessage.expressionResult(): String {
        val (left, operation, right) = text.split(" ").takeLast(n = 3)
        return when (operation) {
            "+" -> left.toInt() + right.toInt()
            "-" -> left.toInt() - right.toInt()
            else -> error(message = "Unknown operation: $operation")
        }.toString()
    }

    /** Reads the numeric choices, excluding the administrator override. */
    private fun SendTextMessage.choices() = assertIs<InlineKeyboardMarkup>(value = replyMarkup)
        .keyboard.flatten().filterIsInstance<CallbackDataInlineKeyboardButton>().filter {
            it.text.toIntOrNull() != null
        }

    /** Picks a wrong answer, even when the generated choices happen to be identical. */
    private fun SendTextMessage.wrongAnswer(): String {
        val result = expressionResult()
        return choices().firstOrNull {
            it.text != result
        }?.callbackData ?: "99"
    }

    /** Starts a two-operand challenge in the group or in an applicant's private chat. */
    private suspend fun PluginScenario.startExpression(
        attempts: Int,
        joinRequest: Boolean = false,
    ): SendTextMessage {
        settings.create(
            ChatSettings(
                chatId = groupId,
                enabled = true,
                reactOnJoinRequest = joinRequest,
                captchaProvider = ExpressionCaptchaProvider(
                    operations = 1,
                    attempts = attempts,
                ),
            ),
        )
        if (joinRequest) {
            requestJoin()
        } else {
            join()
        }
        return bot.requests.filterIsInstance<SendTextMessage>().single()
    }

    /** The correct button still passes on the last attempt. Other senders cannot use up attempts. */
    @Test
    fun expressionAcceptsDisplayedResultOnFinalAttempt() = pluginTest(plugin = CaptchaBotPlugin()) {
        val prompt = startExpression(attempts = 2)
        val result = prompt.expressionResult()
        val answer = prompt.choices().first {
            it.text == result
        }
        val wrongAnswer = prompt.wrongAnswer()
        press(
            data = wrongAnswer,
            sender = adminId,
        )
        press(data = wrongAnswer)
        press(data = answer.callbackData)
        assertTrue(actual = history.havePassedChats(userId = memberId))
    }

    /** The final wrong answer resolves the challenge without another click or time advancing. */
    @Test
    fun finalWrongAnswerImmediatelyFailsExpression() = pluginTest(plugin = CaptchaBotPlugin()) {
        val wrongAnswer = startExpression(attempts = 2).wrongAnswer()
        press(data = wrongAnswer)
        assertIs<AnswerCallbackQuery>(value = bot.requests.last())
        assertTrue(actual = history.getAll(k = memberId).isEmpty())

        press(data = wrongAnswer)
        assertFalse(actual = history.getAll(k = memberId).single().passed)
        assertEquals(
            expected = memberId,
            actual = bot.requests.filterIsInstance<BanChatMember>().single().userId,
        )
    }

    /** With one attempt, a wrong answer in private immediately declines the pending application. */
    @Test
    fun singleWrongAnswerDeclinesJoinRequest() = pluginTest(plugin = CaptchaBotPlugin()) {
        val prompt = startExpression(
            attempts = 1,
            joinRequest = true,
        )
        press(data = prompt.wrongAnswer())
        assertFalse(actual = history.getAll(k = memberId).single().passed)
        assertEquals(
            expected = DeclineChatJoinRequest(
                chatId = groupId,
                userId = memberId,
            ),
            actual = bot.requests.filterIsInstance<DeclineChatJoinRequest>().single(),
        )
    }

    /** Ignoring the challenge consumes the full time allowance, then records failure and bans the member. */
    @Test
    fun timedOutMemberIsBannedAtDeadline() = pluginTest(plugin = CaptchaBotPlugin()) {
        settings.create(
            ChatSettings(
                chatId = groupId,
                enabled = true,
                captchaProvider = SimpleCaptchaProvider(checkTimeSeconds = 15),
            ),
        )
        join()
        elapse(milliseconds = 14_999)
        assertTrue(actual = history.getAll(k = memberId).isEmpty())

        elapse(milliseconds = 1)
        assertFalse(actual = history.getAll(k = memberId).single().passed)
        assertEquals(
            expected = memberId,
            actual = bot.requests.filterIsInstance<BanChatMember>().single().userId,
        )
    }

    /** A join request is checked privately and is only approved after the correct button press. */
    @Test
    fun joinRequestUsesPrivateConfirmation() = pluginTest(plugin = CaptchaBotPlugin()) {
        settings.create(
            ChatSettings(
                chatId = groupId,
                enabled = true,
                reactOnJoinRequest = true,
            ),
        )
        join()
        assertTrue(actual = bot.requests.isEmpty())

        requestJoin()
        val prompt = assertIs<SendTextMessage>(value = bot.requests.single())
        assertEquals(
            expected = memberId,
            actual = prompt.chatId,
        )
        press(data = prompt.confirmation())

        assertEquals(
            expected = ApproveChatJoinRequest(
                chatId = groupId,
                userId = memberId,
            ),
            actual = bot.requests.filterIsInstance<ApproveChatJoinRequest>().single(),
        )
        assertTrue(actual = history.havePassedChats(userId = memberId))
    }

    /** A prior success in a different group can qualify for immediate admission, unless CAS rejects it. */
    @Test
    fun casTakesPriorityOverEarlierSuccess() = pluginTest(plugin = CaptchaBotPlugin()) {
        settings.create(
            ChatSettings(
                chatId = groupId,
                enabled = true,
                reactOnJoinRequest = true,
                autoPassKnown = true,
                casEnabled = true,
            ),
        )
        history.add(
            k = memberId,
            UsersPassInfoRepo.PassInfo(
                chatId = (-1002L).toChatId(),
                passed = true,
                complexity = Complexity.Medium,
            ),
        )

        requestJoin()
        assertIs<ApproveChatJoinRequest>(value = bot.requests.last())
        casBans.add(element = memberId)
        requestJoin()
        assertIs<DeclineChatJoinRequest>(value = bot.requests.last())
        assertEquals(
            expected = 1,
            actual = history.getAll(k = memberId).size,
        )
    }
}
