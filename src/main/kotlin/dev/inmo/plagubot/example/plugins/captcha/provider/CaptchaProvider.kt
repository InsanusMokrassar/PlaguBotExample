package dev.inmo.plagubot.example.plugins.captcha.provider

import com.benasher44.uuid.uuid4
import dev.inmo.kslog.common.e
import dev.inmo.kslog.common.logger
import dev.inmo.micro_utils.coroutines.LinkedSupervisorScope
import dev.inmo.micro_utils.coroutines.runCatchingLogging
import dev.inmo.micro_utils.repos.add
import dev.inmo.plagubot.example.plugins.captcha.db.UsersPassInfoRepo
import dev.inmo.plagubot.example.plugins.captcha.slotMachineReplyMarkup
import dev.inmo.tgbotapi.extensions.api.answers.answer
import dev.inmo.tgbotapi.extensions.api.chat.invite_links.approveChatJoinRequest
import dev.inmo.tgbotapi.extensions.api.chat.invite_links.declineChatJoinRequest
import dev.inmo.tgbotapi.extensions.api.chat.members.banChatMember
import dev.inmo.tgbotapi.extensions.api.chat.members.restrictChatMember
import dev.inmo.tgbotapi.extensions.api.delete
import dev.inmo.tgbotapi.extensions.api.edit.edit
import dev.inmo.tgbotapi.extensions.api.send.send
import dev.inmo.tgbotapi.extensions.api.send.sendDice
import dev.inmo.tgbotapi.extensions.behaviour_builder.BehaviourContext
import dev.inmo.tgbotapi.extensions.behaviour_builder.createSubContextAndDoAsynchronouslyWithUpdatesFilter
import dev.inmo.tgbotapi.extensions.behaviour_builder.expectations.waitMessageDataCallbackQuery
import dev.inmo.tgbotapi.extensions.utils.asSlotMachineReelImage
import dev.inmo.tgbotapi.extensions.utils.calculateSlotMachineResult
import dev.inmo.tgbotapi.extensions.utils.extensions.sameMessage
import dev.inmo.tgbotapi.extensions.utils.types.buttons.dataButton
import dev.inmo.tgbotapi.extensions.utils.types.buttons.inlineKeyboard
import dev.inmo.tgbotapi.libraries.cache.admins.AdminsCacheAPI
import dev.inmo.tgbotapi.types.ReplyParameters
import dev.inmo.tgbotapi.types.Seconds
import dev.inmo.tgbotapi.types.buttons.InlineKeyboardButtons.CallbackDataInlineKeyboardButton
import dev.inmo.tgbotapi.types.chat.Chat
import dev.inmo.tgbotapi.types.chat.ChatPermissions
import dev.inmo.tgbotapi.types.chat.GroupChat
import dev.inmo.tgbotapi.types.chat.User
import dev.inmo.tgbotapi.types.dice.SlotMachineDiceAnimationType
import dev.inmo.tgbotapi.types.message.abstracts.AccessibleMessage
import dev.inmo.tgbotapi.types.toChatId
import dev.inmo.tgbotapi.utils.*
import korlibs.time.DateTime
import korlibs.time.TimeSpan
import korlibs.time.millisecondsLong
import korlibs.time.seconds
import kotlin.random.Random
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient

/** Callback shared by challenges that administrators can cancel. */
internal const val cancelData = "cancel"

/** Mentions [user] by display name, falling back to [defaultName] when both name fields are blank. */
private fun EntitiesBuilder.mention(
    user: User,
    defaultName: String = "User",
): EntitiesBuilder {
    return mention(
        text = listOfNotNull(
            user.lastName.takeIf {
                it.isNotBlank()
            },
            user.firstName.takeIf {
                it.isNotBlank()
            },
        ).takeIf {
            it.isNotEmpty()
        }?.joinToString(separator = " ") ?: defaultName,
        user = user,
    )
}

/** Reports who cancelled the challenge. Notification failures do not affect the result. */
private suspend fun BehaviourContext.sendAdminCanceledMessage(
    chat: Chat,
    captchaSolver: User,
    admin: User
) {
    runCatching {
        send(
            chat = chat,
        ) {
            mention(
                user = admin,
                defaultName = "Admin",
            )
            regular(text = " cancelled captcha for ")
            mention(user = captchaSolver)
        }
    }
}

/**
 * A configurable challenge for new members and join requests.
 *
 * The published captcha plugin used each provider's fully qualified class name as the JSON
 * `type` in `CaptchaChatsSettingsRepo.captchaProvider`. The `@SerialName` values preserve
 * that format across package and class renames. Changing them requires migrating stored settings.
 */
@Serializable
sealed interface CaptchaProvider {
    /** How long each participant has to answer. */
    val checkTimeSpan: TimeSpan

    /** Minimum weight a previous pass needs to satisfy this check. */
    val complexity: Complexity

    /** Owns one participant’s pending messages and answer state. */
    interface CaptchaProviderWorker {
        /** Returns true for success or an administrator override, false for failure and null if delivery failed. */
        suspend fun BehaviourContext.doCaptcha(): Boolean?

        /** Cleans up the messages belonging to the challenge after its outcome is known. */
        suspend fun BehaviourContext.onCloseCaptcha(passed: Boolean?)
    }

    /** Creates an isolated interaction for [user] in [chat] or a private chat for a join request. */
    suspend fun allocateWorker(
        eventDateTime: DateTime,
        chat: GroupChat,
        user: User,
        leftRestrictionsPermissions: ChatPermissions,
        adminsApi: AdminsCacheAPI?,
        kickOnUnsuccess: Boolean,
        reactOnJoinRequest: Boolean
    ): CaptchaProviderWorker

    /**
     * Starts one timed check per user and waits for all checks to finish.
     * Records each resolved outcome in [usersPassInfoRepo]. A pass restores permissions or
     * approves the pending request. A timeout counts as a failure. An undeliverable challenge
     * is reported to the group and leaves the admission decision open.
     */
    suspend fun BehaviourContext.doAction(
        eventDateTime: DateTime,
        chat: GroupChat,
        newUsers: List<User>,
        leftRestrictionsPermissions: ChatPermissions,
        adminsApi: AdminsCacheAPI?,
        kickOnUnsuccess: Boolean,
        joinRequest: Boolean,
        usersPassInfoRepo: UsersPassInfoRepo
    ) {
        val userBanDateTime = eventDateTime + checkTimeSpan
        newUsers.map { user ->
            createSubContextAndDoAsynchronouslyWithUpdatesFilter {
                val worker = allocateWorker(
                    eventDateTime = eventDateTime,
                    chat = chat,
                    user = user,
                    leftRestrictionsPermissions = leftRestrictionsPermissions,
                    adminsApi = adminsApi,
                    kickOnUnsuccess = kickOnUnsuccess,
                    reactOnJoinRequest = joinRequest,
                )
                val deferred = async {
                    runCatchingLogging {
                        with(receiver = worker) {
                            doCaptcha()
                        }
                    }.onFailure {
                        this@CaptchaProvider.logger.e(
                            message = "Unable to do captcha",
                            e = it,
                        )
                    }.getOrElse {
                        false
                    }
                }

                val subscope = LinkedSupervisorScope()
                subscope.launch {
                    delay(timeMillis = (userBanDateTime - eventDateTime).millisecondsLong)
                    subscope.cancel()
                }
                subscope.launch {
                    deferred.await()
                    subscope.cancel()
                }

                subscope.coroutineContext.job.join()

                val passed = runCatching {
                    deferred.getCompleted()
                }.onFailure {
                    deferred.cancel()
                }.getOrElse {
                    false
                }

                when {
                    passed == null -> {
                        send(
                            chat = chat,
                            separator = " ",
                        ) {
                            +"User" + mention(user = user) + underline(text = "blocked me") + ", so, I can't perform check with captcha"
                        }
                    }
                    passed -> {
                        usersPassInfoRepo.add(
                            k = user.id,
                            UsersPassInfoRepo.PassInfo(
                                chatId = chat.id.toChatId(),
                                passed = true,
                                complexity = complexity,
                            ),
                        )
                        if (joinRequest) {
                            runCatchingLogging {
                                approveChatJoinRequest(
                                    chat = chat,
                                    user = user,
                                )
                            }
                        } else {
                            runCatchingLogging {
                                restrictChatMember(
                                    chat = chat,
                                    user = user,
                                    permissions = leftRestrictionsPermissions,
                                )
                            }
                        }
                    }
                    else -> {
                        usersPassInfoRepo.add(
                            k = user.id,
                            UsersPassInfoRepo.PassInfo(
                                chatId = chat.id.toChatId(),
                                passed = false,
                                complexity = complexity,
                            ),
                        )
                        send(
                            chat = chat,
                            separator = " ",
                        ) {
                            +"User" + mention(user = user) + underline(text = "didn't pass") + "captcha"
                        }

                        when {
                            joinRequest -> runCatchingLogging {
                                declineChatJoinRequest(
                                    chatId = chat.id,
                                    userId = user.id,
                                )
                            }
                            kickOnUnsuccess -> banChatMember(
                                chatId = chat.id,
                                user = user,
                            )
                        }
                    }
                }
                with(receiver = worker) {
                    onCloseCaptcha(passed = passed)
                }
            }
        }.joinAll()
    }

    /**
     * Asks the user to reproduce the three symbols of a Telegram slot machine roll in order.
     * `@SerialName` keeps the original JSON `type` so existing slot machine settings still load.
     *
     * @property checkTimeSeconds Time allowed for all three selections.
     * @property captchaText Prompt shown beside the user's name.
     */
    @Serializable
    @SerialName("dev.inmo.plagubot.plugins.captcha.provider.SlotMachineCaptchaProvider")
    data class SlotMachineCaptchaProvider(
        val checkTimeSeconds: Seconds = 60,
        val captchaText: String = "Solve this captcha: "
    ) : CaptchaProvider {
        /** Derives the timeout from the stored number of seconds. */
        @Transient
        override val checkTimeSpan = checkTimeSeconds.seconds

        /** Slot matching uses the medium difficulty threshold. */
        override val complexity: Complexity
            get() = Complexity.Medium

        /**
         * Keeps callbacks for this user separate from concurrent challenges.
         *
         * @property chat Group requesting verification.
         * @property user Participant expected to solve the challenge.
         * @property adminsApi Verifies administrator cancellations when available.
         * @property writeUserDirectly Sends the challenge privately for a pending join request.
         */
        private inner class Worker(
            private val chat: GroupChat,
            private val user: User,
            private val adminsApi: AdminsCacheAPI?,
            private val writeUserDirectly: Boolean
        ) : CaptchaProviderWorker {
            /** Prompt and dice message to remove when the check ends. */
            private val messagesToDelete = mutableListOf<AccessibleMessage>()

            /** Accepts each matching reel in order or a verified administrator cancellation. */
            override suspend fun BehaviourContext.doCaptcha(): Boolean? {
                val baseBuilder: EntitiesBuilderBody = {
                    mention(user = user)
                    regular(text = ", $captchaText")
                }
                val sentMessage = runCatchingLogging {
                    send(
                        chat = if (writeUserDirectly) user else chat,
                    ) {
                        baseBuilder()
                        +": ✖✖✖"
                    }.also {
                        messagesToDelete.add(element = it)
                    }
                }.getOrElse {
                    return null
                }
                val sentDice = sendDice(
                    chat = sentMessage.chat,
                    animationType = SlotMachineDiceAnimationType,
                    replyParameters = ReplyParameters(message = sentMessage),
                    replyMarkup = slotMachineReplyMarkup(adminCancelButton = adminsApi != null),
                ).also {
                    messagesToDelete.add(element = it)
                }
                val reels = sentDice.content.dice.calculateSlotMachineResult()!!
                val leftToClick = mutableListOf(
                    reels.left.asSlotMachineReelImage.text,
                    reels.center.asSlotMachineReelImage.text,
                    reels.right.asSlotMachineReelImage.text,
                )
                val clicked = mutableListOf<String>()
                fun buildTemplate() = "${clicked.joinToString(separator = "")}${leftToClick.joinToString(separator = "") {
                    "✖"
                }}"

                waitMessageDataCallbackQuery().filter {
                    when {
                        !it.message.sameMessage(other = sentDice) -> false
                        it.data == cancelData && adminsApi?.isAdmin(
                            chatId = chat.id,
                            userId = it.user.id,
                        ) == true -> return@filter true
                        it.data == cancelData && adminsApi?.isAdmin(
                            chatId = chat.id,
                            userId = it.user.id,
                        ) != true -> {
                            runCatchingLogging {
                                answer(
                                    callbackQuery = it,
                                    text = "This button is only for admins",
                                )
                            }
                            false
                        }
                        it.user.id != user.id -> {
                            runCatchingLogging {
                                answer(
                                    callbackQuery = it,
                                    text = "This button is not for you",
                                )
                            }
                            false
                        }
                        it.data != leftToClick.first() -> {
                            runCatchingLogging {
                                answer(
                                    callbackQuery = it,
                                    text = "Nope",
                                )
                            }
                            false
                        }
                        else -> {
                            clicked.add(element = leftToClick.removeFirst())
                            runCatchingLogging {
                                answer(
                                    callbackQuery = it,
                                    text = "Ok, next one",
                                )
                            }
                            edit(message = sentMessage) {
                                baseBuilder()
                                +": ${buildTemplate()}"
                            }
                            leftToClick.isEmpty()
                        }
                    }
                }.first()

                return true
            }

            /** Deletes both messages together and falls back to individual deletion if the batch fails. */
            override suspend fun BehaviourContext.onCloseCaptcha(passed: Boolean?) {
                runCatching {
                    delete(messages = messagesToDelete)
                }.onFailure {
                    while (messagesToDelete.isNotEmpty()) {
                        runCatchingLogging {
                            delete(message = messagesToDelete.removeFirst())
                        }
                    }
                }
            }
        }

        /** Allocates per-user state and selects private delivery for a join request. */
        override suspend fun allocateWorker(
            eventDateTime: DateTime,
            chat: GroupChat,
            user: User,
            leftRestrictionsPermissions: ChatPermissions,
            adminsApi: AdminsCacheAPI?,
            kickOnUnsuccess: Boolean,
            reactOnJoinRequest: Boolean
        ): CaptchaProviderWorker = Worker(
            chat = chat,
            user = user,
            adminsApi = adminsApi,
            writeUserDirectly = reactOnJoinRequest,
        )
    }

    /**
     * Checks that the joining user can press a button addressed to them.
     * `@SerialName` preserves the JSON `type` used in saved settings and in the column's SQL default.
     *
     * @property checkTimeSeconds Time allowed for the confirmation.
     * @property captchaText Prompt shown beside the user's name.
     * @property buttonText Label of the confirmation button.
     */
    @Serializable
    @SerialName("dev.inmo.plagubot.plugins.captcha.provider.SimpleCaptchaProvider")
    data class SimpleCaptchaProvider(
        val checkTimeSeconds: Seconds = 60,
        val captchaText: String = "press this button to pass captcha:",
        val buttonText: String = "Press me\uD83D\uDE0A"
    ) : CaptchaProvider {
        /** Derives the timeout from the stored number of seconds. */
        @Transient
        override val checkTimeSpan = checkTimeSeconds.seconds

        /** A confirmation is the easiest challenge. */
        override val complexity: Complexity
            get() = Complexity.Easy

        /**
         * Keeps callbacks for this user separate from concurrent challenges.
         *
         * @property chat Group requesting verification.
         * @property user Participant expected to solve the challenge.
         * @property adminsApi Verifies administrator cancellations when available.
         * @property writeUserDirectly Sends the challenge privately for a pending join request.
         */
        private inner class Worker(
            private val chat: GroupChat,
            private val user: User,
            private val adminsApi: AdminsCacheAPI?,
            private val writeUserDirectly: Boolean
        ) : CaptchaProviderWorker {
            /** Saved for cleanup only after the prompt has been delivered. */
            private var sentMessage: AccessibleMessage? = null

            /** Accepts a matching button press by this user or a verified administrator cancellation. */
            override suspend fun BehaviourContext.doCaptcha(): Boolean? {
                val callbackData = uuid4().toString()
                val sentMessage = runCatchingLogging {
                    send(
                        chat = if (writeUserDirectly) user else chat,
                        replyMarkup = inlineKeyboard {
                            row {
                                dataButton(
                                    text = buttonText,
                                    data = callbackData,
                                )
                            }
                            if (adminsApi != null && !writeUserDirectly) {
                                row {
                                    dataButton(
                                        text = "Cancel (Admins only)",
                                        data = cancelData,
                                    )
                                }
                            }
                        },
                    ) {
                        mention(user = user)
                        regular(text = ", $captchaText")
                    }
                }.getOrElse {
                    return null
                }
                this@Worker.sentMessage = sentMessage

                val pushed = waitMessageDataCallbackQuery().filter {
                    when {
                        !it.message.sameMessage(other = sentMessage) -> false
                        it.data == callbackData && it.user.id == user.id -> true
                        !writeUserDirectly && it.data == cancelData && (adminsApi?.isAdmin(
                            chatId = chat.id,
                            userId = it.user.id,
                        ) == true) -> true
                        it.data == callbackData -> {
                            runCatchingLogging {
                                answer(
                                    callbackQuery = it,
                                    text = "This button is not for you",
                                )
                            }
                            false
                        }
                        it.data == cancelData -> {
                            runCatchingLogging {
                                answer(
                                    callbackQuery = it,
                                    text = "This button is for admins only",
                                )
                            }
                            false
                        }
                        else -> false
                    }
                }.first()

                runCatchingLogging {
                    answer(
                        callbackQuery = pushed,
                        text = when (pushed.data) {
                            cancelData -> "You have cancelled captcha"
                            else -> "Ok, thanks"
                        },
                    )
                }

                return true
            }

            /** Removes the challenge keyboard and prompt if they were sent. */
            override suspend fun BehaviourContext.onCloseCaptcha(passed: Boolean?) {
                sentMessage?.let {
                    delete(message = it)
                }
            }
        }

        /** Allocates per-user state and selects private delivery for a join request. */
        override suspend fun allocateWorker(
            eventDateTime: DateTime,
            chat: GroupChat,
            user: User,
            leftRestrictionsPermissions: ChatPermissions,
            adminsApi: AdminsCacheAPI?,
            kickOnUnsuccess: Boolean,
            reactOnJoinRequest: Boolean
        ): CaptchaProviderWorker = Worker(
            chat = chat,
            user = user,
            adminsApi = adminsApi,
            writeUserDirectly = reactOnJoinRequest,
        )
    }

    /**
     * Presents an arithmetic expression and a keyboard of possible answers.
     * `@SerialName` preserves the original JSON `type` so saved arithmetic challenges still load.
     *
     * @property checkTimeSeconds Time allowed for the entire challenge.
     * @property captchaText Introduction to the expression.
     * @property leftRetriesText Text shown before the remaining retry count.
     * @property maxPerNumber Inclusive upper bound for each operand.
     * @property operations Number of additions and subtractions.
     * @property answers Number of choices, including the correct result.
     * @property attempts Maximum number of answers the user may submit.
     */
    @Serializable
    @SerialName("dev.inmo.plagubot.plugins.captcha.provider.ExpressionCaptchaProvider")
    data class ExpressionCaptchaProvider(
        val checkTimeSeconds: Seconds = 60,
        val captchaText: String = "Solve next captcha:",
        val leftRetriesText: String = "Nope, left retries: ",
        val maxPerNumber: Int = 10,
        val operations: Int = 2,
        val answers: Int = 6,
        val attempts: Int = 3
    ) : CaptchaProvider {
        /** Derives the timeout from the stored number of seconds. */
        @Transient
        override val checkTimeSpan = checkTimeSeconds.seconds

        /** Scores the number of operations and the difference between answer count and allowed attempts. */
        override val complexity: Complexity by lazy {
            var base = Complexity.Medium.weight
            val operationWeight = (Complexity.Medium.weight - Complexity.Easy.weight) / 3
            val answerWeight = (Complexity.Medium.weight - Complexity.Easy.weight) / 3
            base += operationWeight * operations.coerceIn(
                minimumValue = 0,
                maximumValue = 6,
            )
            base += answerWeight * (answers - attempts).coerceIn(
                minimumValue = -3,
                maximumValue = 3,
            )
            Complexity.Custom(weight = base)
        }

        /**
         * Tracks attempts for a single arithmetic challenge.
         *
         * @property chat Group requesting verification.
         * @property user Participant whose answers are counted.
         * @property adminsApi Checks administrator overrides in the group.
         * @property reactOnJoinRequest Sends the expression privately for a pending join request.
         */
        private inner class Worker(
            private val chat: GroupChat,
            private val user: User,
            private val adminsApi: AdminsCacheAPI?,
            private val reactOnJoinRequest: Boolean
        ) : CaptchaProviderWorker {
            /** Saved for cleanup only after the prompt has been delivered. */
            private var sentMessage: AccessibleMessage? = null

            /** Waits for the correct answer or an administrator override while attempts remain. */
            override suspend fun BehaviourContext.doCaptcha(): Boolean? {
                val callbackData = ExpressionBuilder.createExpression(
                    max = maxPerNumber,
                    operationsNumber = operations,
                )
                val correctAnswer = callbackData.first.toString()
                val answers = (0 until answers - 1).map {
                    ExpressionBuilder.generateResult(
                        max = maxPerNumber,
                        operationsNumber = operations,
                    )
                }.toMutableList().also { orderedAnswers ->
                    val correctAnswerPosition = Random.nextInt(until = orderedAnswers.size)
                    orderedAnswers.add(
                        index = correctAnswerPosition,
                        element = callbackData.first,
                    )
                }.toList()
                val sentMessage = runCatchingLogging {
                    send(
                        chat = if (reactOnJoinRequest) user else chat,
                        replyMarkup = inlineKeyboard {
                            answers.map {
                                CallbackDataInlineKeyboardButton(
                                    text = it.toString(),
                                    callbackData = it.toString(),
                                )
                            }.chunked(size = 3).forEach(action = ::add)
                            if (adminsApi != null && !reactOnJoinRequest) {
                                row {
                                    dataButton(
                                        text = "Cancel (Admins only)",
                                        data = cancelData,
                                    )
                                }
                            }
                        },
                    ) {
                        mention(user = user)
                        regular(text = ", $captchaText ")
                        bold(text = callbackData.second)
                    }.also {
                        sentMessage = it
                    }
                }.getOrElse {
                    return null
                }

                var leftAttempts = attempts
                return waitMessageDataCallbackQuery().filter {
                    it.message.sameMessage(other = sentMessage)
                }.takeWhile {
                    leftAttempts > 0
                }.filter { query ->
                    when {
                        !reactOnJoinRequest && adminsApi?.isAdmin(
                            chatId = sentMessage.chat.id,
                            userId = query.user.id,
                        ) == true && query.data == cancelData -> {
                            sendAdminCanceledMessage(
                                chat = sentMessage.chat,
                                captchaSolver = user,
                                admin = query.user,
                            )
                            true
                        }
                        query.user.id != user.id -> {
                            runCatchingLogging {
                                answer(
                                    callbackQuery = query,
                                    text = "It is not for you :)",
                                )
                            }
                            false
                        }
                        query.data == correctAnswer -> {
                            true
                        }
                        else -> {
                            leftAttempts--
                            if (leftAttempts > 0) {
                                runCatchingLogging {
                                    answer(
                                        callbackQuery = query,
                                        text = leftRetriesText + leftAttempts,
                                    )
                                }
                            }
                            false
                        }
                    }
                }.firstOrNull() != null
            }

            /** Removes the challenge keyboard and prompt if they were sent. */
            override suspend fun BehaviourContext.onCloseCaptcha(passed: Boolean?) {
                sentMessage?.let {
                    delete(message = it)
                }
            }
        }

        /** Allocates per-user state and selects private delivery for a join request. */
        override suspend fun allocateWorker(
            eventDateTime: DateTime,
            chat: GroupChat,
            user: User,
            leftRestrictionsPermissions: ChatPermissions,
            adminsApi: AdminsCacheAPI?,
            kickOnUnsuccess: Boolean,
            reactOnJoinRequest: Boolean
        ): CaptchaProviderWorker = Worker(
            chat = chat,
            user = user,
            adminsApi = adminsApi,
            reactOnJoinRequest = reactOnJoinRequest,
        )
    }
}
