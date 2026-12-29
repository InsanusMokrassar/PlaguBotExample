package dev.inmo.plagubot.example.plugins.bans.models

import kotlinx.serialization.Serializable

/**
 * Moderation settings for a chat or topic.
 *
 * @property warningsUntilBan Number of warnings that triggers a ban attempt.
 * @property allowWarnAdmins Whether administrators can receive warnings.
 * @property enabled Legacy flag used when stored settings omit [workMode].
 * @property workMode Roles allowed to use moderation commands in this chat.
 */
@Serializable
internal data class ChatSettings(
    val warningsUntilBan: Int = 3,
    val allowWarnAdmins: Boolean = true,
    @Deprecated("use workMode instead")
    val enabled: Boolean = true,
    val workMode: WorkMode = if (enabled) WorkMode.Enabled else WorkMode.Disabled,
)
