package dev.inmo.plagubot.example.plugins.bans.models

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Controls who can issue warning commands.
 *
 * The published ban plugin wrote each variant's fully qualified name to `workMode.type`
 * in the JSON stored in `BanPluginChatsSettingsTable.userId`. Each `@SerialName` pins
 * that value across package and class renames. Changing it requires migrating stored settings.
 */
@Serializable
sealed interface WorkMode {
    /** Modes that let administrators manage warnings and ban senders. */
    sealed interface EnabledForAdmins : WorkMode {
        /**
         * Only administrators can use the moderation commands.
         * `@SerialName` retains the original `.Default` suffix stored in `workMode.type`.
         */
        @Serializable
        @SerialName("dev.inmo.plagubot.plugins.bans.models.WorkMode.EnabledForAdmins.Default")
        companion object Default : EnabledForAdmins
    }

    /** Modes that let ordinary members alert administrators with a warning command. */
    sealed interface EnabledForUsers : WorkMode {
        /**
         * Only ordinary members can issue warning requests.
         * `@SerialName` retains the original `.Default` suffix stored in `workMode.type`.
         */
        @Serializable
        @SerialName("dev.inmo.plagubot.plugins.bans.models.WorkMode.EnabledForUsers.Default")
        companion object Default : EnabledForUsers
    }

    /**
     * Members can request moderation and administrators can act on those requests.
     * `@SerialName` keeps the original `workMode.type` readable after the package move.
     */
    @Serializable
    @SerialName("dev.inmo.plagubot.plugins.bans.models.WorkMode.Enabled")
    data object Enabled : WorkMode, EnabledForAdmins, EnabledForUsers

    /**
     * Disables warning requests, warning changes and direct bans.
     * `@SerialName` preserves the `workMode.type` value in previously disabled chats.
     */
    @Serializable
    @SerialName("dev.inmo.plagubot.plugins.bans.models.WorkMode.Disabled")
    data object Disabled : WorkMode
}
