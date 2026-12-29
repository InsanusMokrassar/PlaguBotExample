package dev.inmo.plagubot.example.plugins

import dev.inmo.plagubot.example.plugins.bans.models.WorkMode
import dev.inmo.plagubot.example.plugins.bans.utils.banPluginSerialFormat
import dev.inmo.plagubot.example.plugins.captcha.provider.CaptchaProvider
import dev.inmo.plagubot.example.plugins.captcha.provider.CaptchaProvider.ExpressionCaptchaProvider
import dev.inmo.plagubot.example.plugins.captcha.provider.CaptchaProvider.SimpleCaptchaProvider
import dev.inmo.plagubot.example.plugins.captcha.provider.CaptchaProvider.SlotMachineCaptchaProvider
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals

/** Checks the JSON stored by the published plugins before they moved into the bot. */
class PluginSerializationTest {
    /** All four modes must keep their original discriminator in stored ban settings. */
    @Test
    fun banModesKeepStoredNames() {
        val modes = mapOf(
            "Enabled" to WorkMode.Enabled,
            "Disabled" to WorkMode.Disabled,
            "EnabledForAdmins.Default" to WorkMode.EnabledForAdmins.Default,
            "EnabledForUsers.Default" to WorkMode.EnabledForUsers.Default,
        )

        modes.forEach { (name, mode) ->
            val stored = """{"type":"dev.inmo.plagubot.plugins.bans.models.WorkMode.$name"}"""
            assertEquals(
                expected = mode,
                actual = banPluginSerialFormat.decodeFromString<WorkMode>(string = stored),
            )
            assertEquals(
                expected = stored,
                actual = banPluginSerialFormat.encodeToString<WorkMode>(value = mode),
            )
        }
    }

    /** Each provider must still read and write the original type and custom timeout. */
    @Test
    fun captchaProvidersKeepStoredNames() {
        val providers = mapOf(
            "SimpleCaptchaProvider" to SimpleCaptchaProvider(checkTimeSeconds = 45),
            "SlotMachineCaptchaProvider" to SlotMachineCaptchaProvider(checkTimeSeconds = 45),
            "ExpressionCaptchaProvider" to ExpressionCaptchaProvider(checkTimeSeconds = 45),
        )

        providers.forEach { (name, provider) ->
            val stored = """{"type":"dev.inmo.plagubot.plugins.captcha.provider.$name","checkTimeSeconds":45}"""
            assertEquals(
                expected = provider,
                actual = Json.decodeFromString<CaptchaProvider>(string = stored),
            )
            assertEquals(
                expected = stored,
                actual = Json.encodeToString<CaptchaProvider>(value = provider),
            )
        }
    }
}
