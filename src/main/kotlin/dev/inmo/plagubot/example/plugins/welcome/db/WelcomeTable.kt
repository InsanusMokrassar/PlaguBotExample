package dev.inmo.plagubot.example.plugins.welcome.db

import dev.inmo.micro_utils.repos.exposed.ExposedRepo
import dev.inmo.micro_utils.repos.exposed.initTable
import dev.inmo.plagubot.example.plugins.welcome.model.ChatSettings
import dev.inmo.tgbotapi.types.IdChatIdentifier
import dev.inmo.tgbotapi.types.MessageId
import dev.inmo.tgbotapi.types.MessageThreadId
import dev.inmo.tgbotapi.types.RawChatId
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.Transaction
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.transactions.transaction

/**
 * Stores one welcome message reference per target chat. Reads and removals also match the topic.
 *
 * @param database Database in which to initialize the `welcome` table.
 */
internal class WelcomeTable(
    /** Runs all transactions for this table. */
    override val database: Database
) : Table("welcome"), ExposedRepo {
    /** Chat that receives the welcome message when members join. */
    val targetChatIdColumn = long(name = "targetChatId").uniqueIndex()

    /** Destination topic, or null for a chat without a specified topic. */
    val targetThreadIdColumn = long(name = "targetThreadId").nullable().default(defaultValue = null)

    /** Chat containing the administrator's original message. */
    val sourceChatIdColumn = long(name = "sourceChatId")

    /** Topic of the original message, if specified. */
    val sourceThreadIdColumn = long(name = "sourceThreadId").nullable().default(defaultValue = null)

    /** Message to copy from [sourceChatIdColumn]. */
    val sourceMessageIdColumn = long(name = "sourceMessageId")

    /** All topics in a target chat share a single row. */
    override val primaryKey: PrimaryKey = PrimaryKey(firstColumn = targetChatIdColumn)

    init {
        initTable()
    }

    /** Reads the exact chat and topic match in the current transaction, returning null if absent. */
    private fun Transaction.getInTransaction(chatId: IdChatIdentifier) = selectAll().where {
        targetChatIdColumn.eq(t = chatId.chatId.long).and(
            op = chatId.threadId?.long?.let {
                targetThreadIdColumn.eq(t = it)
            } ?: targetThreadIdColumn.isNull(),
        )
    }.limit(count = 1).firstOrNull()?.let {
        ChatSettings(
            targetChatId = IdChatIdentifier(
                chatId = RawChatId(long = it[targetChatIdColumn]),
                threadId = it[targetThreadIdColumn]?.let(block = ::MessageThreadId),
            ),
            sourceChatId = IdChatIdentifier(
                chatId = RawChatId(long = it[sourceChatIdColumn]),
                threadId = it[sourceThreadIdColumn]?.let(block = ::MessageThreadId),
            ),
            sourceMessageId = it[sourceMessageIdColumn].let(block = ::MessageId),
        )
    }

    /** Returns the saved welcome for [chatId] or null when its chat or topic does not match. */
    fun get(chatId: IdChatIdentifier): ChatSettings? = transaction(db = database) {
        getInTransaction(chatId = chatId)
    }

    /**
     * Replaces the target chat's welcome in one transaction, even when the topic changes.
     *
     * @return True if the database reported an inserted row.
     */
    fun set(chatSettings: ChatSettings): Boolean = transaction(db = database) {
        deleteWhere {
            targetChatIdColumn.eq(t = chatSettings.targetChatId.chatId.long)
        }
        insert {
            it[targetChatIdColumn] = chatSettings.targetChatId.chatId.long
            it[targetThreadIdColumn] = chatSettings.targetChatId.threadId?.long
            it[sourceChatIdColumn] = chatSettings.sourceChatId.chatId.long
            it[sourceThreadIdColumn] = chatSettings.sourceChatId.threadId?.long
            it[sourceMessageIdColumn] = chatSettings.sourceMessageId.long
        }.insertedCount > 0
    }

    /**
     * Removes the welcome matching both the chat and topic in [chatId].
     *
     * @return The removed settings, or null if there was no match.
     */
    fun unset(chatId: IdChatIdentifier): ChatSettings? = transaction(db = database) {
        getInTransaction(chatId = chatId)?.also {
            deleteWhere {
                targetChatIdColumn.eq(t = chatId.chatId.long).and(
                    op = chatId.threadId?.long?.let {
                        targetThreadIdColumn.eq(t = it)
                    } ?: targetThreadIdColumn.isNull(),
                )
            }
        }
    }
}
