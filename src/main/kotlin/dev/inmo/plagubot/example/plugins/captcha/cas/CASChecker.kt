package dev.inmo.plagubot.example.plugins.captcha.cas

import dev.inmo.tgbotapi.types.UserId

/** Looks up Telegram users in the CAS ban list. */
interface CASChecker {
    /** Returns true if CAS lists [userId] as banned. */
    suspend fun isBanned(userId: UserId): Boolean
}
