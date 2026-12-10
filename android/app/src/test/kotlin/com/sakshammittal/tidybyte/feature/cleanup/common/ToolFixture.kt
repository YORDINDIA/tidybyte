package com.sakshammittal.tidybyte.feature.cleanup.common

import android.os.Looper
import androidx.lifecycle.SavedStateHandle
import com.sakshammittal.tidybyte.core.data.api.LedgerEvent
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.delete.CleanupDeleteFlow
import com.sakshammittal.tidybyte.fakes.FakeAccessRepository
import com.sakshammittal.tidybyte.fakes.FakeCleanupLedger
import com.sakshammittal.tidybyte.fakes.FakeMediaMutations
import com.sakshammittal.tidybyte.fakes.FakeMediaRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.robolectric.Shadows.shadowOf

/** The fakes behind one Cleanup tool test: the library, the trash engine, the ledger and the app scope. */
class ToolFixture(library: List<MediaItem>) {
    val access = FakeAccessRepository()
    val media = FakeMediaRepository(library, access.state)
    val mutations = FakeMediaMutations()
    val ledger = FakeCleanupLedger()

    /** `AppContainer.appScope`; unconfined, so a confirmed delete runs before the next line of the test. */
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    val flow = CleanupDeleteFlow(media, access, mutations, ledger)

    /** The ledger rows with the time set to 0, for equality checks. */
    val ledgerRows: List<LedgerEvent> get() = ledger.events.value.map { it.copy(atMs = 0) }

    fun close() = appScope.cancel()
}

/** Runs what the ViewModel posted to the main thread. */
fun idleMain() = shadowOf(Looper.getMainLooper()).idle()

/** What process death keeps of [handle]: its values, in a new handle. */
fun afterProcessDeath(handle: SavedStateHandle) = SavedStateHandle(handle.keys().associateWith { handle.get<Any>(it) })

/** A confirmed delete of [items] through the tool's [ItemToolViewModel.delete]: the bar, then the dialog's Delete. */
fun ItemListViewModel.confirmDelete(items: List<MediaItem>) {
    delete.request(items)
    delete.confirm()
    idleMain()
}
