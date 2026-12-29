package dev.inmo.plagubot.example.plugins.captcha.db

import dev.inmo.micro_utils.repos.exposed.initTable
import dev.inmo.micro_utils.repos.exposed.onetomany.AbstractExposedKeyValuesRepo
import dev.inmo.plagubot.example.plugins.captcha.provider.Complexity
import dev.inmo.tgbotapi.types.ChatId
import dev.inmo.tgbotapi.types.RawChatId
import dev.inmo.tgbotapi.types.UserId
import dev.inmo.tgbotapi.types.toChatId
import kotlinx.serialization.Serializable
import org.jetbrains.exposed.v1.core.Column
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.greaterEq
import org.jetbrains.exposed.v1.core.statements.UpdateBuilder
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.transactions.transaction

/**
 * Records captcha outcomes across chats so a group can admit users who already passed a comparable check.
 *
 * @param database Database that owns the existing `passed_users_info` table.
 */
class UsersPassInfoRepo(database: Database) : AbstractExposedKeyValuesRepo<UserId, UsersPassInfoRepo.PassInfo>(
    database,
    "passed_users_info",
) {
    /**
     * One completed check.
     *
     * @property chatId Group that requested the check.
     * @property passed Whether the user was admitted.
     * @property complexity Difficulty of this specific challenge.
     */
    @Serializable
    data class PassInfo(
        val chatId: ChatId,
        val passed: Boolean,
        val complexity: Complexity
    )

    /** Telegram account being checked. */
    private val userIdColumn = long(name = "user_id")
    /** Group where the check was requested. */
    private val chatIdColumn = long(name = "chat_id")
    /** Successful checks can qualify a user for automatic admission. */
    private val passedColumn = bool(name = "passed")
    /** Numeric difficulty used in threshold queries. */
    private val complexityColumn = integer(name = "complexity")

    /** Groups all attempts by Telegram account. */
    override val keyColumn: Column<Long>
        get() = userIdColumn

    /** Matches attempts by the requested user. */
    override val selectById: (UserId) -> Op<Boolean> = {
        userIdColumn.eq(t = it.chatId.long)
    }

    /** Matches the group and outcome regardless of the challenge difficulty. */
    override val selectByValue: (PassInfo) -> Op<Boolean> = {
        chatIdColumn.eq(t = it.chatId.chatId.long).and(op = passedColumn.eq(t = it.passed))
    }

    /** Reads the account identifier from a stored attempt. */
    override val ResultRow.asKey: UserId
        get() = UserId(chatId = RawChatId(long = get(expression = userIdColumn)))

    /** Restores the group, outcome and difficulty from the row. */
    override val ResultRow.asObject: PassInfo
        get() = PassInfo(
            chatId = ChatId(chatId = RawChatId(long = get(expression = chatIdColumn))),
            passed = get(expression = passedColumn),
            complexity = Complexity(weight = get(expression = complexityColumn)),
        )

    init {
        initTable()
    }

    /** Stores the attempt for [k] with the numeric weight of its difficulty. */
    override fun insert(
        k: UserId,
        v: PassInfo,
        it: UpdateBuilder<Int>,
    ) {
        it[userIdColumn] = k.chatId.long
        it[chatIdColumn] = v.chatId.chatId.long
        it[passedColumn] = v.passed
        it[complexityColumn] = v.complexity.weight
    }

    /** Returns the chat of each successful attempt by [userId] meeting the optional [minComplexity]. */
    fun getPassedChats(
        userId: UserId,
        minComplexity: Complexity? = null,
    ): List<ChatId> = transaction(db = database) {
        selectAll().where {
            val op = selectById(userId).and(op = passedColumn.eq(t = true))

            minComplexity?.let {
                op.and(op = complexityColumn.greaterEq(t = minComplexity.weight))
            } ?: op
        }.map {
            it[chatIdColumn].toChatId()
        }
    }

    /** Checks whether [userId] has passed at least one qualifying challenge in any chat. */
    fun havePassedChats(
        userId: UserId,
        minComplexity: Complexity? = null,
    ): Boolean = transaction(db = database) {
        selectAll().where {
            val op = selectById(userId).and(op = passedColumn.eq(t = true))

            minComplexity?.let {
                op.and(op = complexityColumn.greaterEq(t = minComplexity.weight))
            } ?: op
        }.limit(count = 1).count() > 0L
    }
}
