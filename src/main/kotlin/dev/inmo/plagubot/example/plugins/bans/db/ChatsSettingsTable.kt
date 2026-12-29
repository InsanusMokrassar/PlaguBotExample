package dev.inmo.plagubot.example.plugins.bans.db

import dev.inmo.micro_utils.repos.KeyValueRepo
import dev.inmo.micro_utils.repos.exposed.initTable
import dev.inmo.micro_utils.repos.exposed.keyvalue.AbstractExposedKeyValueRepo
import dev.inmo.plagubot.example.plugins.bans.models.ChatSettings
import dev.inmo.plagubot.example.plugins.bans.utils.banPluginSerialFormat
import dev.inmo.tgbotapi.types.IdChatIdentifier
import dev.inmo.tgbotapi.types.MessageThreadId
import dev.inmo.tgbotapi.types.RawChatId
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.statements.UpdateBuilder
import org.jetbrains.exposed.v1.jdbc.Database

/** Stores moderation settings by chat and optional message thread. */
internal typealias ChatsSettingsTable = KeyValueRepo<IdChatIdentifier, ChatSettings>

/**
 * Persists moderation settings as JSON in the existing ban plugin table.
 *
 * @param database Database in which to initialize and access the settings table.
 */
private class ExposedChatsSettingsTable(
    database: Database
) : AbstractExposedKeyValueRepo<IdChatIdentifier, ChatSettings>(
    database,
    "BanPluginChatsSettingsTable",
) {
    /** Telegram chat ID shared by all topics in the chat. */
    override val keyColumn = long(name = "chatId")

    /** Topic ID, or null for settings that belong to the chat itself. */
    private val threadIdColumn = long(name = "threadId").nullable().default(defaultValue = null)

    /** Serialized settings stored under the original column name `userId`. */
    private val chatSettingsColumn = text(name = "userId")

    /** Matches the chat and thread together, including a null thread for the chat itself. */
    override val selectById: (IdChatIdentifier) -> Op<Boolean> = {
        keyColumn.eq(t = it.chatId.long).and(
            op = it.threadId?.long?.let {
                threadIdColumn.eq(t = it)
            } ?: threadIdColumn.isNull(),
        )
    }

    /** Compares the exact JSON representation written by [update]. */
    override val selectByValue: (ChatSettings) -> Op<Boolean> = {
        chatSettingsColumn.eq(
            t = banPluginSerialFormat.encodeToString(
                serializer = ChatSettings.serializer(),
                value = it,
            ),
        )
    }

    /** Reconstructs the chat identifier with its optional topic ID. */
    override val ResultRow.asKey: IdChatIdentifier
        get() = IdChatIdentifier(
            chatId = RawChatId(long = get(expression = keyColumn)),
            threadId = get(expression = threadIdColumn)?.let(block = ::MessageThreadId),
        )

    /** Decodes the stored settings, applying model defaults for missing fields. */
    override val ResultRow.asObject: ChatSettings
        get() = banPluginSerialFormat.decodeFromString(
            deserializer = ChatSettings.serializer(),
            string = get(expression = chatSettingsColumn),
        )

    init {
        initTable()
    }

    /** Writes [v] to the settings column without changing the chat or thread. */
    override fun update(
        k: IdChatIdentifier,
        v: ChatSettings,
        it: UpdateBuilder<Int>,
    ) {
        it[chatSettingsColumn] = banPluginSerialFormat.encodeToString(
            serializer = ChatSettings.serializer(),
            value = v,
        )
    }

    /** Writes both parts of [k] when inserting a new settings row. */
    override fun insertKey(
        k: IdChatIdentifier,
        v: ChatSettings,
        it: UpdateBuilder<Int>,
    ) {
        it[keyColumn] = k.chatId.long
        it[threadIdColumn] = k.threadId?.long
    }
}

/** Creates a settings repository and initializes its table in this database. */
internal val Database.chatsSettingsTable: ChatsSettingsTable
    get() = ExposedChatsSettingsTable(database = this)
