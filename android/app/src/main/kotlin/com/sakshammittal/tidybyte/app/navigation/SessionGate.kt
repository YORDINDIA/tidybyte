package com.sakshammittal.tidybyte.app.navigation

import java.lang.ref.WeakReference

/** A swipe session that can hold deletions the user has not confirmed. */
interface GatedSession {
    /** True when marks are pending and not (kept for later in a saved deck) (PRD §2.5). */
    val needsDeletionDecision: Boolean

    /** Shows the exit dialog. */
    fun requestDeletionReview()
}

/**
 * Parks deep links while a session holds unconfirmed marks (PRD §2.5, §7; SAFE-15). The newest link wins.
 * A session sets [active] when it starts; the gate holds it weakly.
 */
class SessionGate {
    private var session: WeakReference<GatedSession>? = null

    var active: GatedSession?
        get() = session?.get()
        set(value) {
            session = value?.let(::WeakReference)
        }

    var parked: DeepLink? = null
        private set

    /** True when [link] was parked: do not navigate. The session then shows its exit dialog. */
    fun parkIfNeeded(link: DeepLink): Boolean {
        val current = active?.takeIf { it.needsDeletionDecision } ?: return false
        parked = link
        current.requestDeletionReview()
        return true
    }

    /** The parked link once no session holds unconfirmed marks, and clears it; else null. */
    fun takeParked(): DeepLink? =
        if (active?.needsDeletionDecision == true) null else parked.also { parked = null }

    /** A tab tap is an explicit destination: a parked link must not replay over it. */
    fun clearParked() {
        parked = null
    }
}
