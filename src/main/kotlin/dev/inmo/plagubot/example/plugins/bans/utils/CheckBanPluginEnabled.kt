package dev.inmo.plagubot.example.plugins.bans.utils

import dev.inmo.plagubot.example.plugins.bans.enableCommand
import dev.inmo.plagubot.example.plugins.bans.models.ChatSettings
import dev.inmo.plagubot.example.plugins.bans.models.WorkMode
import dev.inmo.tgbotapi.extensions.api.send.reply
import dev.inmo.tgbotapi.extensions.behaviour_builder.BehaviourContext
import dev.inmo.tgbotapi.types.message.abstracts.ChatMessage
import dev.inmo.tgbotapi.utils.botCommand

/**
 * Checks the sender's role against [chatSettings] and replies to [sourceMessage] on denial.
 *
 * @param fromAdmin Whether the sender has administrator privileges in the chat.
 * @return Whether the command can proceed to its own permission checks.
 */
internal suspend fun BehaviourContext.checkBanPluginEnabled(
    sourceMessage: ChatMessage,
    chatSettings: ChatSettings,
    fromAdmin: Boolean
): Boolean {
    return when (chatSettings.workMode) {
        WorkMode.Disabled -> {
            reply(
                to = sourceMessage,
                separator = " ",
            ) {
                +"Ban plugin is disabled in this chat. Use"
                botCommand(command = enableCommand)
                +"to enable ban plugin for everybody"
            }
            false
        }
        WorkMode.Enabled -> true
        WorkMode.EnabledForAdmins -> {
            if (!fromAdmin) {
                reply(
                    to = sourceMessage,
                    separator = " ",
                ) {
                    +"Ban plugin is disabled for users in this chat. Ask admins to use"
                    botCommand(command = enableCommand)
                    +"to enable ban plugin for everybody"
                }
                false
            } else {
                true
            }
        }
        WorkMode.EnabledForUsers -> {
            if (fromAdmin) {
                reply(
                    to = sourceMessage,
                    separator = " ",
                ) {
                    +"Ban plugin is disabled for admins in this chat. Use"
                    botCommand(command = enableCommand)
                    +"to enable ban plugin for everybody"
                }
                false
            } else {
                true
            }
        }
    }
}
