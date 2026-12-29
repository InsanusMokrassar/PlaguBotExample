package dev.inmo.plagubot.example.plugins

import dev.inmo.kslog.common.KSLog
import dev.inmo.micro_utils.coroutines.defaultSafelyExceptionHandler
import dev.inmo.plagubot.example.CustomPlugin
import dev.inmo.tgbotapi.requests.chat.members.UnbanChatMember
import kotlin.test.Test
import kotlin.test.assertEquals

/** Verifies automatic handling of changes to a group member's status. */
class CustomPluginTest {
    /** The current unban request targets the actor in the update's `from` field. */
    @Test
    fun unbanTargetsAdministratorWhoKickedMember() {
        val logger = KSLog.default
        val handler = defaultSafelyExceptionHandler
        try {
            pluginTest(plugin = CustomPlugin()) {
                kickMember()

                assertEquals(
                    expected = UnbanChatMember(
                        chatId = groupId,
                        userId = adminId,
                        onlyIfBanned = true,
                    ),
                    actual = bot.requests.filterIsInstance<UnbanChatMember>().single(),
                )
            }
        } finally {
            defaultSafelyExceptionHandler = handler
            KSLog.default = logger
        }
    }
}
