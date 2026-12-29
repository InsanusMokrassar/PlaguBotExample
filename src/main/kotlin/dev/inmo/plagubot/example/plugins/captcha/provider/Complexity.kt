package dev.inmo.plagubot.example.plugins.captcha.provider

import kotlinx.serialization.Serializable

/** Difficulty of a challenge, ordered by the numeric weight stored in the user's pass history. */
@Serializable
sealed interface Complexity : Comparable<Complexity> {
    /** A previous result qualifies when its weight is at least the requested weight. */
    val weight: Int

    /** Single-button challenge. */
    @Serializable
    data object Easy : Complexity {
        /** Lowest predefined threshold. */
        override val weight: Int = Int.MAX_VALUE / 2 - Int.MAX_VALUE / 4
    }

    /** Slot machine challenge and baseline for arithmetic checks. */
    @Serializable
    data object Medium : Complexity {
        /** Middle of the supported positive weight range. */
        override val weight: Int = Int.MAX_VALUE / 2
    }

    /** Highest predefined difficulty. */
    @Serializable
    data object Hard : Complexity {
        /** Threshold above [Medium] for more demanding challenges. */
        override val weight: Int = Int.MAX_VALUE / 2 + Int.MAX_VALUE / 4
    }

    /**
     * A difficulty computed from the challenge parameters.
     *
     * @property weight Exact score to retain when saving the result.
     */
    @Serializable
    class Custom(override val weight: Int) : Complexity

    /** Compares predefined and computed difficulties on the same scale. */
    override fun compareTo(other: Complexity): Int = weight.compareTo(other = other.weight)

    /** Reconstructs difficulty values from the pass history table. */
    companion object {
        /** Recognizes predefined scores and preserves other values as [Custom]. */
        operator fun invoke(weight: Int) = when (weight) {
            Easy.weight -> Easy
            Medium.weight -> Medium
            Hard.weight -> Hard
            else -> Custom(weight = weight)
        }
    }
}
