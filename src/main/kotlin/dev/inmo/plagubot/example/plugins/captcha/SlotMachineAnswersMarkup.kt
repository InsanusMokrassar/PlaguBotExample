package dev.inmo.plagubot.example.plugins.captcha

import dev.inmo.plagubot.example.plugins.captcha.provider.cancelData
import dev.inmo.tgbotapi.extensions.utils.SlotMachineReelImage
import dev.inmo.tgbotapi.extensions.utils.types.buttons.dataButton
import dev.inmo.tgbotapi.extensions.utils.types.buttons.inlineKeyboard
import dev.inmo.tgbotapi.types.buttons.InlineKeyboardButtons.CallbackDataInlineKeyboardButton
import dev.inmo.tgbotapi.types.buttons.InlineKeyboardButtons.InlineKeyboardButton
import dev.inmo.tgbotapi.types.buttons.InlineKeyboardMarkup
import dev.inmo.tgbotapi.utils.row

/** Returns whether this string is a case-sensitive prefix of [target]. */
infix fun String.startingOf(target: String) = target.startsWith(prefix = this)

/** Two choices per row, with each reel symbol serving as both label and callback data. */
private val buttonsPreset: List<List<InlineKeyboardButton>> = SlotMachineReelImage.values().toList().chunked(size = 2).map {
    it.map {
        CallbackDataInlineKeyboardButton(
            text = it.text,
            callbackData = it.text,
        )
    }
}

/** Builds the reel keyboard and adds a cancel row when [adminCancelButton] is enabled. */
fun slotMachineReplyMarkup(
    adminCancelButton: Boolean = false
): InlineKeyboardMarkup {
    return inlineKeyboard {
        buttonsPreset.forEach(action = ::add)
        if (adminCancelButton) {
            row {
                dataButton(
                    text = "Cancel (Admins only)",
                    data = cancelData,
                )
            }
        }
    }
}
