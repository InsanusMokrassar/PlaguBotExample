package dev.inmo.plagubot.example.plugins

import dev.inmo.micro_utils.repos.add
import dev.inmo.micro_utils.repos.set
import dev.inmo.plagubot.example.plugins.bans.db.chatsSettingsTable
import dev.inmo.plagubot.example.plugins.bans.db.warningsTable
import dev.inmo.plagubot.example.plugins.bans.models.ChatSettings as BanSettings
import dev.inmo.plagubot.example.plugins.bans.models.WorkMode
import dev.inmo.plagubot.example.plugins.captcha.db.UsersPassInfoRepo
import dev.inmo.plagubot.example.plugins.captcha.db.UsersPassInfoRepo.PassInfo
import dev.inmo.plagubot.example.plugins.captcha.provider.Complexity
import dev.inmo.plagubot.example.plugins.welcome.db.WelcomeTable
import dev.inmo.plagubot.example.plugins.welcome.model.ChatSettings as WelcomeSettings
import dev.inmo.tgbotapi.types.MessageId
import dev.inmo.tgbotapi.types.toChatId
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Exercises the plugin repositories across independent SQLite transactions. */
class PluginStorageTest {
    /** Group whose records are changed by the tests. */
    private val group = (-1001L).toChatId()

    /** A second group used to check that changes stay local to the first. */
    private val otherGroup = (-1002L).toChatId()

    /** Telegram account shared by both groups. */
    private val user = 101L.toChatId()

    /** A missing row is distinct from saved defaults, and each group retains its own policy. */
    @Test
    fun banSettingsPreserveDefaultsAndCustomPolicies() = runBlocking {
        withTestDatabase { database ->
            val settings = database.chatsSettingsTable
            val custom = BanSettings(
                warningsUntilBan = 6,
                allowWarnAdmins = false,
                workMode = WorkMode.EnabledForAdmins.Default,
            )

            assertNull(actual = settings.get(k = group))
            settings.set(
                k = group,
                v = BanSettings(),
            )
            settings.set(
                k = otherGroup,
                v = custom,
            )

            assertEquals(
                expected = BanSettings(
                    warningsUntilBan = 3,
                    allowWarnAdmins = true,
                    workMode = WorkMode.Enabled,
                ),
                actual = settings.get(k = group),
            )
            assertEquals(
                expected = custom,
                actual = settings.get(k = otherGroup),
            )
        }
    }

    /** Clearing a user's warnings leaves other users and the same user's other groups untouched. */
    @Test
    fun warningsAreClearedByGroupAndUser() = runBlocking {
        withTestDatabase { database ->
            val warnings = database.warningsTable
            val key = group to user
            val otherUserKey = group to 102L.toChatId()
            val otherGroupKey = otherGroup to user

            warnings.add(
                k = key,
                MessageId(long = 11),
                MessageId(long = 12),
            )
            warnings.add(
                k = otherUserKey,
                MessageId(long = 13),
            )
            warnings.add(
                k = otherGroupKey,
                MessageId(long = 14),
            )

            assertEquals(
                expected = 2L,
                actual = warnings.count(k = key),
            )
            warnings.clear(k = key)

            assertTrue(actual = warnings.getAll(k = key).isEmpty())
            assertEquals(
                expected = listOf(element = MessageId(long = 13)),
                actual = warnings.getAll(k = otherUserKey),
            )
            assertEquals(
                expected = listOf(element = MessageId(long = 14)),
                actual = warnings.getAll(k = otherGroupKey),
            )
        }
    }

    /** A successful check qualifies at its own difficulty and below, while failures never qualify. */
    @Test
    fun captchaPassesRequireSuccessAtOrAboveMinimumDifficulty() = runBlocking {
        withTestDatabase { database ->
            val passes = UsersPassInfoRepo(database = database)
            passes.add(
                k = user,
                PassInfo(
                    chatId = group,
                    passed = true,
                    complexity = Complexity.Medium,
                ),
                PassInfo(
                    chatId = otherGroup,
                    passed = false,
                    complexity = Complexity.Hard,
                ),
            )

            val passed = listOf(element = group)
            val expectedChats = mapOf(
                null to passed,
                Complexity.Easy to passed,
                Complexity.Medium to passed,
                Complexity.Hard to emptyList(),
            )
            expectedChats.forEach { (minimum, chats) ->
                assertEquals(
                    expected = chats,
                    actual = passes.getPassedChats(
                        userId = user,
                        minComplexity = minimum,
                    ),
                    message = "Minimum difficulty $minimum",
                )
                assertEquals(
                    expected = chats.isNotEmpty(),
                    actual = passes.havePassedChats(
                        userId = user,
                        minComplexity = minimum,
                    ),
                    message = "Minimum difficulty $minimum",
                )
            }

            assertFalse(actual = passes.havePassedChats(userId = 102L.toChatId()))
        }
    }

    /** Replacing and removing a welcome affects only its target and returns the last saved message. */
    @Test
    fun welcomeCanBeReplacedAndRemovedIndependentlyPerGroup() = runBlocking {
        withTestDatabase { database ->
            val welcomes = WelcomeTable(database = database)
            val original = WelcomeSettings(
                targetChatId = group,
                sourceChatId = user,
                sourceMessageId = MessageId(long = 21),
            )
            val other = original.copy(targetChatId = otherGroup)
            val replacement = original.copy(sourceMessageId = MessageId(long = 22))

            assertTrue(actual = welcomes.set(chatSettings = original))
            assertTrue(actual = welcomes.set(chatSettings = other))
            assertEquals(
                expected = original,
                actual = welcomes.get(chatId = group),
            )

            assertTrue(actual = welcomes.set(chatSettings = replacement))
            assertEquals(
                expected = replacement,
                actual = welcomes.unset(chatId = group),
            )
            assertNull(actual = welcomes.get(chatId = group))
            assertNull(actual = welcomes.unset(chatId = group))
            assertEquals(
                expected = other,
                actual = welcomes.get(chatId = otherGroup),
            )
        }
    }
}
