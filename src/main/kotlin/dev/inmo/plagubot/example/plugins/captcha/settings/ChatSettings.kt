package dev.inmo.plagubot.example.plugins.captcha.settings

import dev.inmo.plagubot.example.plugins.captcha.provider.CaptchaProvider
import dev.inmo.plagubot.example.plugins.captcha.provider.CaptchaProvider.SimpleCaptchaProvider
import dev.inmo.tgbotapi.types.IdChatIdentifier
import kotlinx.serialization.Serializable

/**
 * Captcha policy for one chat. New chats start with verification disabled.
 *
 * @property chatId Chat whose newcomers are subject to this policy.
 * @property captchaProvider Challenge type, difficulty and time limit.
 * @property autoRemoveCommands Delete processed captcha commands.
 * @property autoRemoveEvents Delete service messages announcing new members.
 * @property kickOnUnsuccess Ban members who fail. Failed join requests are always declined.
 * @property enabled Run the configured checks for newcomers.
 * @property casEnabled Treat a CAS ban as a failure before checking previous passes.
 * @property reactOnJoinRequest Challenge applicants privately before approval. Otherwise check new members in the group.
 * @property autoPassKnown Accept a previous pass in any chat at the same or higher difficulty.
 */
@Serializable
data class ChatSettings(
    val chatId: IdChatIdentifier,
    val captchaProvider: CaptchaProvider = SimpleCaptchaProvider(),
    val autoRemoveCommands: Boolean = false,
    val autoRemoveEvents: Boolean = true,
    val kickOnUnsuccess: Boolean = true,
    val enabled: Boolean = false,
    val casEnabled: Boolean = false,
    val reactOnJoinRequest: Boolean = false,
    val autoPassKnown: Boolean = false
)
