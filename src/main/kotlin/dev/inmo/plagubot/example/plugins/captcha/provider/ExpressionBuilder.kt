package dev.inmo.plagubot.example.plugins.captcha.provider

import kotlin.random.Random

/** Generates expressions and alternative results from the same operand and operation ranges. */
internal object ExpressionBuilder {
    /** Operations available when generating a challenge. */
    private sealed interface ExpressionOperation {
        /** Adds the next operand. */
        data object PlusExpressionOperation : ExpressionOperation {
            /** Symbol displayed between the operands. */
            override fun asString(): String = "+"

            /** Applies this operation to the running total. */
            override fun Int.perform(other: Int): Int = plus(other = other)
        }

        /** Subtracts the next operand. */
        data object MinusExpressionOperation : ExpressionOperation {
            /** Symbol displayed between the operands. */
            override fun asString(): String = "-"

            /** Applies this operation to the running total. */
            override fun Int.perform(other: Int): Int = minus(other = other)
        }

        /** Returns the symbol to display. */
        fun asString(): String

        /** Applies the next operand to the current result. */
        fun Int.perform(other: Int): Int
    }

    /** Candidate operations, sampled independently for each step. */
    private val expressions =
        listOf(
            ExpressionOperation.PlusExpressionOperation,
            ExpressionOperation.MinusExpressionOperation,
        )

    /** Chooses an operand between zero and [max], inclusive. */
    private fun createNumber(max: Int) = Random.nextInt(until = max + 1)

    /** Generates one alternative answer without constructing display text. */
    fun generateResult(
        max: Int,
        operationsNumber: Int = 1,
    ): Int {
        val operations = (0 until operationsNumber).map {
            expressions.random()
        }
        var current = createNumber(max = max)
        operations.forEach {
            val rightOne = createNumber(max = max)
            current = it.run {
                current.perform(other = rightOne)
            }
        }
        return current
    }

    /** Returns the evaluated result together with the expression shown to the participant. */
    fun createExpression(
        max: Int,
        operationsNumber: Int = 1,
    ): Pair<Int, String> {
        val operations = (0 until operationsNumber).map {
            expressions.random()
        }
        var current = createNumber(max = max)
        var numbersString = "$current"
        operations.forEach {
            val rightOne = createNumber(max = max)
            current = it.run {
                current.perform(other = rightOne)
            }
            numbersString += " ${it.asString()} $rightOne"
        }
        return current to numbersString
    }
}
