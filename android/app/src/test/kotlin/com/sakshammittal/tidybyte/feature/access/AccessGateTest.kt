package com.sakshammittal.tidybyte.feature.access

import com.sakshammittal.tidybyte.core.media.api.MediaAccess
import com.sakshammittal.tidybyte.core.platform.PermissionAsk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The root gate rules without Compose (iOS `RootView.offerLimitedLibraryPickerIfNeeded`). */
class AccessGateTest {
    @Test
    fun anUnavailableCountDoesNotOpenOrConsumeThePhotoPicker() = runTest {
        var attempt = 0
        val gate = AccessGate({ if (++attempt == 1) error("No cursor") else 0 })
        assertFalse(gate.shouldOfferPicker(MediaAccess.Partial, onboarded = true, requesting = false))
        assertFalse(gate.offered)
        assertTrue(gate.shouldOfferPicker(MediaAccess.Partial, onboarded = true, requesting = false))
    }

    @Test
    fun onlyNoAccessShowsThePermissionPage() {
        val gate = AccessGate({ 0 })
        assertTrue(gate.showsPermissionPage(MediaAccess.None))
        assertFalse(gate.showsPermissionPage(MediaAccess.Partial))
        assertFalse(gate.showsPermissionPage(MediaAccess.Full))
    }

    /** SAFE-17: under partial access the offer depends on what is visible, never on what is missing. */
    @Test
    fun safe17_offersOnceWhenPartialShowsNothing() = runTest {
        val gate = AccessGate({ 0 })
        assertFalse(gate.shouldOfferPicker(MediaAccess.Full, onboarded = true, requesting = false))
        assertFalse(gate.shouldOfferPicker(MediaAccess.Partial, onboarded = false, requesting = false))
        assertFalse(gate.shouldOfferPicker(MediaAccess.Partial, onboarded = true, requesting = true))
        assertTrue(gate.shouldOfferPicker(MediaAccess.Partial, onboarded = true, requesting = false))
        assertFalse(gate.shouldOfferPicker(MediaAccess.Partial, onboarded = true, requesting = false))
    }

    @Test
    fun aPartialLibraryWithPhotosHandsTheOfferBack() = runTest {
        var visible = 3
        val gate = AccessGate({ visible })
        assertFalse(gate.shouldOfferPicker(MediaAccess.Partial, onboarded = true, requesting = false))
        assertFalse(gate.offered)
        visible = 0
        assertTrue(gate.shouldOfferPicker(MediaAccess.Partial, onboarded = true, requesting = false))
    }

    @Test
    fun interruptedCountDoesNotConsumeThePickerOffer() = runTest {
        val started = CompletableDeferred<Unit>()
        val count = CompletableDeferred<Int>()
        val gate = AccessGate({ started.complete(Unit); count.await() })
        val first = launch { gate.shouldOfferPicker(MediaAccess.Partial, onboarded = true, requesting = false) }
        started.await()
        assertFalse(gate.offered)
        assertFalse(gate.shouldOfferPicker(MediaAccess.Partial, onboarded = true, requesting = false))
        first.cancelAndJoin()
        count.complete(0)
        assertTrue(gate.shouldOfferPicker(MediaAccess.Partial, onboarded = true, requesting = false))
    }

    @Test
    fun aRestoredGateDoesNotOfferAgain() = runTest {
        assertFalse(AccessGate({ 0 }, offered = true).shouldOfferPicker(MediaAccess.Partial, onboarded = true, requesting = false))
    }

    @Test
    fun permissionAskStates() {
        assertEquals(PermissionAsk.NotAsked, PermissionAsk.of(hasAsked = false, rationale = false))
        assertEquals(PermissionAsk.Denied, PermissionAsk.of(hasAsked = true, rationale = true))
        assertEquals(PermissionAsk.DeniedForever, PermissionAsk.of(hasAsked = true, rationale = false))
    }

    @Test
    fun selectPhotosOnlyForPartialAccessThatShowsNothing() {
        val gate = AccessGate({ 0 })
        assertTrue(gate.showsSelectPhotos(MediaAccess.Partial, 0))
        assertFalse(gate.showsSelectPhotos(MediaAccess.Partial, null))
        assertFalse(gate.showsSelectPhotos(MediaAccess.Partial, 3))
        assertFalse(gate.showsSelectPhotos(MediaAccess.Full, 0))
        assertTrue(gate.showsNoPhotosFound(MediaAccess.Full, 0))
        assertFalse(gate.showsNoPhotosFound(MediaAccess.Full, null))
        assertFalse(gate.showsNoPhotosFound(MediaAccess.Partial, 0))
    }
}
