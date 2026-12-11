package com.sakshammittal.tidybyte.feature.swipe.motion

import com.sakshammittal.tidybyte.feature.swipe.deck.DeckAction
import com.sakshammittal.tidybyte.feature.swipe.deck.resolveRelease

/**
 * What a released drag decides in the Motion Photo review. Forward (Keep, mirrored in RTL by [resolveRelease]) converts;
 * backward (Delete) keeps the motion. Album, Skip and a null release do nothing (SAFE-01).
 */
internal fun motionDecision(release: DeckAction?): Boolean? = when (release) {
    DeckAction.Keep -> true
    DeckAction.Delete -> false
    DeckAction.Album, DeckAction.Skip, null -> null
}

/**
 * The swipe state of a Motion Photo review (iOS `LivePhotoReviewDeck`). A decision is `true` to convert the photo to a
 * still and `false` to keep its motion. Undo stops at [undoFloor]: the decisions of an earlier visit stay until the
 * review changes them.
 */
data class MotionReviewDeck(
    val ids: List<String>,
    val index: Int = 0,
    val decisions: Map<String, Boolean> = emptyMap(),
    val undoFloor: Int = 0,
) {
    val current: String? get() = ids.getOrNull(index)
    val isFinished: Boolean get() = index >= ids.size
    val canUndo: Boolean get() = index > undoFloor
    val markedIds: List<String> get() = ids.filter { decisions[it] == true }

    fun decide(convert: Boolean): MotionReviewDeck {
        val id = current ?: return this
        return copy(index = index + 1, decisions = decisions + (id to convert))
    }

    fun undo(): MotionReviewDeck {
        if (!canUndo) return this
        return copy(index = index - 1, decisions = decisions - ids[index - 1])
    }

    /** Flips a decided photo between convert and keep (the review grid's checkbox). */
    fun toggle(id: String): MotionReviewDeck {
        val convert = decisions[id] ?: return this
        return copy(decisions = decisions + (id to !convert))
    }

    companion object {
        /**
         * Decided photos first, in list order, then the rest. The deck resumes after the decided ones (iOS
         * `LivePhotoReviewDeck.init`). [saved] keys that are not in [keys] are dropped.
         */
        fun of(keys: List<String>, saved: Map<String, Boolean>): MotionReviewDeck {
            val decided = keys.filter { it in saved }
            val undecided = keys.filter { it !in saved }
            val listed = keys.toSet()
            return MotionReviewDeck(
                ids = decided + undecided,
                index = decided.size,
                decisions = saved.filterKeys { it in listed },
                undoFloor = decided.size,
            )
        }
    }
}
