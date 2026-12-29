package dev.inmo.plagubot.example.plugins

import dev.inmo.micro_utils.repos.set
import dev.inmo.plagubot.example.plugins.bans.BanPlugin
import dev.inmo.plagubot.example.plugins.bans.db.ChatsSettingsTable
import dev.inmo.plagubot.example.plugins.bans.db.WarningsTable
import dev.inmo.plagubot.example.plugins.bans.models.ChatSettings
import dev.inmo.plagubot.example.plugins.bans.models.WorkMode
import dev.inmo.tgbotapi.requests.chat.members.BanChatMember
import dev.inmo.tgbotapi.requests.send.SendTextMessage
import dev.inmo.tgbotapi.types.toChatId
import org.koin.core.qualifier.named
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Exercises moderation through Telegram commands and inspects the resulting requests and stored state. */
class BanPluginTest {
    /** The command handler uses this named repository for per-group policies. */
    private val PluginScenario.settings: ChatsSettingsTable
        get() = koin.get(qualifier = named(name = "chatsSettingsTable"))

    /** Counts only the warnings for the targeted member of this group. */
    private suspend fun PluginScenario.warningCount() =
        koin.get<WarningsTable>(qualifier = named(name = "warningsTable")).count(k = groupId to memberId)

    /** Disabling moderation stops warnings from administrators and alerts from members. */
    @Test
    fun disableCommandBlocksWarningsForEveryone() = pluginTest(plugin = BanPlugin()) {
        command(text = "/disable_ban_plugin")
        assertEquals(
            expected = WorkMode.Disabled,
            actual = settings.get(k = groupId)?.workMode,
        )

        command(
            text = "/warn",
            replyTo = memberId,
        )
        command(
            text = "/warn",
            sender = memberId,
            replyTo = adminId,
        )
        assertEquals(
            expected = 0L,
            actual = warningCount(),
        )
        assertEquals(
            expected = 2,
            actual = bot.requests.filterIsInstance<SendTextMessage>().count {
                "/enable_ban_plugin" in it.text
            },
        )
    }

    /** Enabling a disabled group restores both roles and keeps the group's other settings. */
    @Test
    fun enableCommandRestoresDisabledGroup() = pluginTest(plugin = BanPlugin()) {
        val initial = ChatSettings(
            warningsUntilBan = 5,
            allowWarnAdmins = false,
            workMode = WorkMode.Disabled,
        )
        settings.set(
            k = groupId,
            v = initial,
        )
        command(text = "/enable_ban_plugin")
        assertEquals(
            expected = initial.copy(workMode = WorkMode.Enabled),
            actual = settings.get(k = groupId),
        )
    }

    /** Neither mode command is available to ordinary group members. */
    @Test
    fun membersCannotChangeMode() = pluginTest(plugin = BanPlugin()) {
        settings.set(
            k = groupId,
            v = ChatSettings(workMode = WorkMode.EnabledForAdmins.Default),
        )
        command(
            text = "/disable_ban_plugin",
            sender = memberId,
        )
        command(
            text = "/enable_ban_plugin",
            sender = memberId,
        )
        assertEquals(
            expected = WorkMode.EnabledForAdmins.Default,
            actual = settings.get(k = groupId)?.workMode,
        )
    }

    /** A rejected threshold should leave the prior value intact and show a usable command. */
    @Test
    fun invalidThresholdReturnsUsage() = pluginTest(plugin = BanPlugin()) {
        command(text = "/set_chat_warnings_count 4")
        command(text = "/set_chat_warnings_count 0")
        assertEquals(
            expected = 4,
            actual = settings.get(k = groupId)?.warningsUntilBan,
        )
        assertContains(
            charSequence = bot.requests.filterIsInstance<SendTextMessage>().last().text,
            other = "/set_chat_warnings_count 3",
        )
    }

    /** Only reaching the configured threshold triggers a ban for the target of the reply. */
    @Test
    fun warningsTriggerBanAtConfiguredLimit() = pluginTest(plugin = BanPlugin()) {
        command(text = "/set_chat_warnings_count 2")
        command(
            text = "/warn",
            replyTo = memberId,
        )

        assertEquals(
            expected = 1L,
            actual = warningCount(),
        )
        assertTrue(actual = bot.requests.filterIsInstance<BanChatMember>().isEmpty())

        command(
            text = "/warning",
            replyTo = memberId,
        )
        val ban = bot.requests.filterIsInstance<BanChatMember>().single()
        assertEquals(
            expected = groupId,
            actual = ban.chatId,
        )
        assertEquals(
            expected = memberId,
            actual = ban.userId,
        )
    }

    /** Removing one warning updates the count reported for the member, without banning them. */
    @Test
    fun unwarnRemovesOneWarning() = pluginTest(plugin = BanPlugin()) {
        repeat(times = 2) {
            command(
                text = "/warn",
                replyTo = memberId,
            )
        }
        command(
            text = "/unwarn",
            replyTo = memberId,
        )
        command(
            text = "/ban_count_warns",
            sender = memberId,
        )

        assertEquals(
            expected = 1L,
            actual = warningCount(),
        )
        assertContains(
            charSequence = bot.requests.filterIsInstance<SendTextMessage>().last().text,
            other = "1/3",
        )
    }

    /** Ordinary users can alert the administrators but cannot issue warnings or direct bans. */
    @Test
    fun memberWarningAlertsAdminsWithoutModerating() = pluginTest(plugin = BanPlugin()) {
        val reporter = 103L.toChatId()
        command(
            text = "/warn",
            sender = reporter,
            replyTo = memberId,
        )
        command(
            text = "/ban",
            sender = reporter,
            replyTo = memberId,
        )

        assertEquals(
            expected = 0L,
            actual = warningCount(),
        )
        val notification = assertIs<SendTextMessage>(value = bot.requests.single())
        assertContains(
            charSequence = notification.text,
            other = "Admin",
        )
    }

    /** Direct bans require a reply and a work mode that grants administrators access. */
    @Test
    fun directBanRequiresEnabledAdminAndTarget() = pluginTest(plugin = BanPlugin()) {
        settings.set(
            k = groupId,
            v = ChatSettings(workMode = WorkMode.EnabledForUsers.Default),
        )
        command(
            text = "/ban",
            replyTo = memberId,
        )
        assertTrue(actual = bot.requests.isEmpty())

        settings.set(
            k = groupId,
            v = ChatSettings(workMode = WorkMode.EnabledForAdmins.Default),
        )
        command(text = "/ban")
        assertIs<SendTextMessage>(value = bot.requests.single())

        command(
            text = "/ban",
            replyTo = memberId,
        )
        assertEquals(
            expected = memberId,
            actual = bot.requests.filterIsInstance<BanChatMember>().single().userId,
        )
    }
}
