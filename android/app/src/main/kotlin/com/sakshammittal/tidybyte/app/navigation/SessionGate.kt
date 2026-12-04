package com.sakshammittal.tidybyte.app.navigation

import java.lang.ref.WeakReference
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate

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
    private val parkedLink = MutableStateFlow<DeepLink?>(null)

    var active: GatedSession?
        get() = session?.get()
        set(value) {
            session = value?.let(::WeakReference)
        }

    val parked: StateFlow<DeepLink?> = parkedLink.asStateFlow()

    /** True when [link] was parked: do not navigate. The session then shows its exit dialog. */
    fun parkIfNeeded(link: DeepLink): Boolean {
        val current = active?.takeIf { it.needsDeletionDecision } ?: return false
        parkedLink.value = link
        current.requestDeletionReview()
        return true
    }

    /** The parked link once no session holds unconfirmed marks, and clears it; else null. */
    fun takeParked(): DeepLink? =
        if (active?.needsDeletionDecision == true) null else parkedLink.getAndUpdate { null }

    /** A tab tap is an explicit destination: a parked link must not replay over it. */
    fun clearParked() {
        parkedLink.value = null
    }
}
