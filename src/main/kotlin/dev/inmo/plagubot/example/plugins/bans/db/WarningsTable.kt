package dev.inmo.plagubot.example.plugins.bans.db

import dev.inmo.micro_utils.repos.KeyValuesRepo
import dev.inmo.micro_utils.repos.exposed.onetomany.ExposedKeyValuesRepo
import dev.inmo.micro_utils.repos.mappers.withMapper
import dev.inmo.plagubot.example.plugins.bans.utils.banPluginSerialFormat
import dev.inmo.tgbotapi.types.*
import kotlinx.serialization.Serializable
import org.jetbrains.exposed.v1.jdbc.Database

/** Groups warning message IDs by the chat and the user or channel receiving the warnings. */
internal typealias WarningsTable = KeyValuesRepo<
    Pair<
        @Serializable(FullChatIdentifierSerializer::class) IdChatIdentifier,
        @Serializable(FullChatIdentifierSerializer::class) IdChatIdentifier,
    >,
    MessageId,
>

/** Opens the warning table using JSON keys and numeric Telegram message IDs. */
internal val Database.warningsTable: WarningsTable
    get() = ExposedKeyValuesRepo(
        database = this,
        keyColumnAllocator = {
            text(name = "chatToUser")
        },
        valueColumnAllocator = {
            long(name = "messageId")
        },
        tableName = "BanPluginWarningsTable",
    ).withMapper<Pair<IdChatIdentifier, IdChatIdentifier>, MessageId, String, Long>(
        keyToToFrom = {
            banPluginSerialFormat.decodeFromString(string = this)
        },
        keyFromToTo = {
            banPluginSerialFormat.encodeToString(value = this)
        },
        valueToToFrom = {
            MessageId(long = this)
        },
        valueFromToTo = {
            this.long
        },
    )
