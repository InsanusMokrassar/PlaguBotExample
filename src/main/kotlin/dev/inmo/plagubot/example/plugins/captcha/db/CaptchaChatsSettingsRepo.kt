package dev.inmo.plagubot.example.plugins.captcha.db

import dev.inmo.micro_utils.repos.exposed.AbstractExposedCRUDRepo
import dev.inmo.micro_utils.repos.exposed.initTable
import dev.inmo.plagubot.example.plugins.captcha.provider.CaptchaProvider
import dev.inmo.plagubot.example.plugins.captcha.provider.CaptchaProvider.SimpleCaptchaProvider
import dev.inmo.plagubot.example.plugins.captcha.settings.ChatSettings
import dev.inmo.tgbotapi.types.IdChatIdentifier
import dev.inmo.tgbotapi.types.MessageThreadId
import dev.inmo.tgbotapi.types.RawChatId
import kotlinx.serialization.json.Json
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.or
import org.jetbrains.exposed.v1.core.statements.InsertStatement
import org.jetbrains.exposed.v1.core.statements.UpdateBuilder
import org.jetbrains.exposed.v1.jdbc.Database

/** Reads the provider JSON stored by earlier versions even when it contains extra fields. */
private val captchaProviderSerialFormat = Json {
    ignoreUnknownKeys = true
}

/** SQL default for groups without a custom challenge. */
private val defaultCaptchaProviderValue = captchaProviderSerialFormat.encodeToString(
    serializer = CaptchaProvider.serializer(),
    value = SimpleCaptchaProvider(),
)

/**
 * Persists the captcha settings for each group using the original table and column names.
 *
 * @property database Connection used for settings transactions.
 */
class CaptchaChatsSettingsRepo(
    override val database: Database
) : AbstractExposedCRUDRepo<ChatSettings, IdChatIdentifier, ChatSettings>(
    tableName = "CaptchaChatsSettingsRepo",
) {
    /** Telegram group identifier. */
    private val chatIdColumn = long(name = "chatId")
    /** Optional forum topic associated with the settings. */
    private val threadIdColumn = long(name = "threadId").nullable().default(defaultValue = null)
    /** Serialized provider and its challenge parameters. */
    private val captchaProviderColumn = text(name = "captchaProvider").apply {
        default(defaultValue = defaultCaptchaProviderValue)
    }

    /** Whether captcha commands should be removed. */
    private val autoRemoveCommandsColumn = bool(name = "autoRemoveCommands")
    /** Whether to remove join notifications. */
    private val autoRemoveEventsColumn = bool(name = "autoRemoveEvents").apply {
        default(defaultValue = true)
    }
    /** Enables checks for this group. */
    private val enabledColumn = bool(name = "enabled").default(defaultValue = true)
    /** Whether to remove members who fail a check. */
    private val kickOnUnsuccessColumn = bool(name = "kick").default(defaultValue = true)
    /** Enables screening through CAS before sending the challenge. */
    private val casColumn = bool(name = "cas").default(defaultValue = true)
    /** Selects checks before admission for groups with join requests. */
    private val reactOnJoinRequestColumn = bool(name = "react_on_join_request").default(defaultValue = false)
    /** Allows prior successes to satisfy a new challenge. */
    private val autoPassKnownColumn = bool(name = "auto_pass_known").default(defaultValue = false)

    /** The existing schema stores one record per group. */
    override val primaryKey = PrimaryKey(firstColumn = chatIdColumn)

    /** Matches a list of groups and their optional topics. */
    override val selectByIds: (List<IdChatIdentifier>) -> Op<Boolean> = {
        fun IdChatIdentifier.createEq() = chatIdColumn.eq(t = chatId.long).and(
            op = threadId?.let {
                threadIdColumn.eq(t = it.long)
            } ?: threadIdColumn.isNull(),
        )
        it.foldRight(initial = Op.FALSE as Op<Boolean>) { input, acc ->
            acc.or(op = input.createEq())
        }
    }

    /** Reconstructs the stored group and topic identifier. */
    override val ResultRow.asId: IdChatIdentifier
        get() = IdChatIdentifier(
            chatId = RawChatId(long = get(expression = chatIdColumn)),
            threadId = get(expression = threadIdColumn)?.let(block = ::MessageThreadId),
        )

    /** Takes the identifier from the chat settings being inserted. */
    override fun createAndInsertId(
        value: ChatSettings,
        it: UpdateBuilder<Int>,
    ): IdChatIdentifier {
        it[chatIdColumn] = value.chatId.chatId.long
        it[threadIdColumn] = value.chatId.threadId?.long
        return value.chatId
    }

    /** Writes a replacement provider and all policy flags without changing the group identifier. */
    override fun update(
        id: IdChatIdentifier?,
        value: ChatSettings,
        it: UpdateBuilder<Int>,
    ) {
        it[captchaProviderColumn] = captchaProviderSerialFormat.encodeToString(
            serializer = CaptchaProvider.serializer(),
            value = value.captchaProvider,
        )
        it[autoRemoveCommandsColumn] = value.autoRemoveCommands
        it[autoRemoveEventsColumn] = value.autoRemoveEvents
        it[enabledColumn] = value.enabled
        it[kickOnUnsuccessColumn] = value.kickOnUnsuccess
        it[casColumn] = value.casEnabled
        it[reactOnJoinRequestColumn] = value.reactOnJoinRequest
        it[autoPassKnownColumn] = value.autoPassKnown
    }

    /** Reads back the settings after an insertion, including database defaults. */
    override fun InsertStatement<Number>.asObject(value: ChatSettings): ChatSettings = ChatSettings(
        chatId = IdChatIdentifier(
            chatId = RawChatId(long = get(column = chatIdColumn)),
            threadId = get(column = threadIdColumn)?.let(block = ::MessageThreadId),
        ),
        captchaProvider = captchaProviderSerialFormat.decodeFromString(
            deserializer = CaptchaProvider.serializer(),
            string = get(column = captchaProviderColumn),
        ),
        autoRemoveCommands = get(column = autoRemoveCommandsColumn),
        autoRemoveEvents = get(column = autoRemoveEventsColumn),
        enabled = get(column = enabledColumn),
        kickOnUnsuccess = get(column = kickOnUnsuccessColumn),
        casEnabled = get(column = casColumn),
        reactOnJoinRequest = get(column = reactOnJoinRequestColumn),
        autoPassKnown = get(column = autoPassKnownColumn),
    )

    /** Looks up a single record by the group primary key. */
    override val selectById: (IdChatIdentifier) -> Op<Boolean> = {
        chatIdColumn.eq(t = it.chatId.long)
    }

    /** Restores a saved challenge and the group's verification policy. */
    override val ResultRow.asObject: ChatSettings
        get() = ChatSettings(
            chatId = asId,
            captchaProvider = captchaProviderSerialFormat.decodeFromString(
                deserializer = CaptchaProvider.serializer(),
                string = get(expression = captchaProviderColumn),
            ),
            autoRemoveCommands = get(expression = autoRemoveCommandsColumn),
            autoRemoveEvents = get(expression = autoRemoveEventsColumn),
            enabled = get(expression = enabledColumn),
            kickOnUnsuccess = get(expression = kickOnUnsuccessColumn),
            casEnabled = get(expression = casColumn),
            reactOnJoinRequest = get(expression = reactOnJoinRequestColumn),
            autoPassKnown = get(expression = autoPassKnownColumn),
        )

    init {
        initTable()
    }
}
