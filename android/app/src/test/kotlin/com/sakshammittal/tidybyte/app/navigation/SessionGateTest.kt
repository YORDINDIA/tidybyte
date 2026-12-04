package com.sakshammittal.tidybyte.app.navigation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionGateTest {
    private class Session(var pending: Boolean) : GatedSession {
        var reviews = 0
        override val needsDeletionDecision get() = pending
        override fun requestDeletionReview() {
            reviews++
        }
    }

    @Test
    fun parksWhileMarksAreUnconfirmedAndReplaysTheNewestLinkAfter() {
        val gate = SessionGate()
        val session = Session(true)
        gate.active = session

        assertTrue(gate.parkIfNeeded(DeepLink.Storage))
        assertTrue(gate.parkIfNeeded(DeepLink.Activity))
        assertEquals(2, session.reviews)
        assertNull(gate.takeParked())

        session.pending = false
        assertEquals(DeepLink.Activity, gate.takeParked())
        assertNull(gate.takeParked())
    }

    @Test
    fun doesNotParkWithoutAGatedSession() {
        val gate = SessionGate()
        assertFalse(gate.parkIfNeeded(DeepLink.Swipe))
        gate.active = Session(false)
        assertFalse(gate.parkIfNeeded(DeepLink.Swipe))
        assertNull(gate.parked.value)
    }

    @Test
    fun clearParkedDropsTheLink() {
        val gate = SessionGate()
        val session = Session(true)
        gate.active = session
        gate.parkIfNeeded(DeepLink.Storage)
        gate.clearParked()
        session.pending = false
        assertNull(gate.takeParked())
    }

    @Test
    fun idHandoffGivesTheKeysOnce() {
        val handoff = IdHandoff()
        val id = handoff.put(listOf("external_primary:1", "external_primary:2"))
        assertEquals(listOf("external_primary:1", "external_primary:2"), handoff.take(id))
        assertNull(handoff.take(id))
    }
}
