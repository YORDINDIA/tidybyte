package com.sakshammittal.tidybyte.app

import android.app.Application
import android.util.Log
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.preferencesDataStoreFile
import com.sakshammittal.tidybyte.app.navigation.IdHandoff
import com.sakshammittal.tidybyte.app.navigation.SessionGate
import com.sakshammittal.tidybyte.core.analysis.DefaultAnalysisEngine
import com.sakshammittal.tidybyte.core.analysis.api.AnalysisEngine
import com.sakshammittal.tidybyte.core.data.api.CleanupLedger
import com.sakshammittal.tidybyte.core.data.api.ScanRepository
import com.sakshammittal.tidybyte.core.data.db.TidyDatabase
import com.sakshammittal.tidybyte.core.data.guard.FingerprintAssetKeyGuard
import com.sakshammittal.tidybyte.core.data.journal.CompressionJournal
import com.sakshammittal.tidybyte.core.data.ledger.RoomCleanupLedger
import com.sakshammittal.tidybyte.core.data.prefs.Preferences
import com.sakshammittal.tidybyte.core.data.scan.DefaultScanRepository
import com.sakshammittal.tidybyte.core.data.scan.SavedScanStore
import com.sakshammittal.tidybyte.core.media.access.AndroidAccessRepository
import com.sakshammittal.tidybyte.core.media.api.AccessRepository
import com.sakshammittal.tidybyte.core.media.api.AssetKeyGuard
import com.sakshammittal.tidybyte.core.media.api.LibraryChangeSource
import com.sakshammittal.tidybyte.core.media.api.MediaAccess
import com.sakshammittal.tidybyte.core.media.api.MediaMutations
import com.sakshammittal.tidybyte.core.media.api.MediaRepository
import com.sakshammittal.tidybyte.core.media.api.ThumbnailLoader
import com.sakshammittal.tidybyte.core.media.consent.ConsentLauncher
import com.sakshammittal.tidybyte.core.media.monitor.MediaStoreChangeMonitor
import com.sakshammittal.tidybyte.core.media.mutation.MediaStoreMutations
import com.sakshammittal.tidybyte.core.media.store.MediaStoreRepository
import com.sakshammittal.tidybyte.core.media.thumbnail.LruThumbnailLoader
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Manual DI: one per process, created by `TidyApplication`. Every dependency is a lazy singleton, so creating
 * the container does no work. Mutations and scans run in [appScope], so a closed screen cannot cancel them.
 */
class AppContainer(private val app: Application) {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val db: TidyDatabase by lazy { TidyDatabase.build(app) }

    val preferences: Preferences by lazy {
        Preferences(
            PreferenceDataStoreFactory.create(
                corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
                produceFile = { app.preferencesDataStoreFile("settings") },
            ),
        )
    }

    val savedScans: SavedScanStore by lazy { SavedScanStore(File(app.filesDir, "scans")) }

    val consent = ConsentLauncher()
    val gate = SessionGate()
    val handoff = IdHandoff()

    val access: AccessRepository by lazy<AccessRepository> { AndroidAccessRepository(app) }

    // The guard reads media and media takes this monitor, so the monitor gets the guard through a provider.
    val changes: LibraryChangeSource by lazy<LibraryChangeSource> {
        MediaStoreChangeMonitor(app, preferences, { keyGuard }, access, appScope)
    }
    val media: MediaRepository by lazy<MediaRepository> { MediaStoreRepository(app, db.moves(), changes) }
    val thumbnails: ThumbnailLoader by lazy<ThumbnailLoader> { LruThumbnailLoader(app) }
    val mutations: MediaMutations by lazy<MediaMutations> { MediaStoreMutations(app, access, consent::launch) }
    val keyGuard: AssetKeyGuard by lazy<AssetKeyGuard> { FingerprintAssetKeyGuard(db.fingerprints(), media, access) }
    val analysis: AnalysisEngine by lazy<AnalysisEngine> { DefaultAnalysisEngine(app) }
    val scans: ScanRepository by lazy<ScanRepository> { DefaultScanRepository(appScope, savedScans, media, access) }
    val ledger: CleanupLedger by lazy<CleanupLedger> { RoomCleanupLedger(db.ledger(), db.compression(), preferences) }
    val journal: CompressionJournal by lazy { CompressionJournal(db.compression(), db.fingerprints(), media, access) }

    private val journalSettled = AtomicBoolean(false)

    /**
     * Every resume: read the permissions again, then sync the library (the key guard re-maps first on a new
     * MediaStore version). The first resume with full access in a process also settles the compression journal.
     * No compression batch can run before that resume, so the journal sees only rows from a crashed run.
     */
    fun onResume() {
        access.refresh()
        appScope.launch {
            media.sync()
            if (access.state.value.media == MediaAccess.Full && journalSettled.compareAndSet(false, true)) {
                try {
                    journal.reconcile()
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    Log.w("AppContainer", "Journal reconcile failed; it runs again in the next process", e)
                }
            }
        }
    }

    /** The app went to the background: save every running scan's newest checkpoint. */
    fun onStop() {
        appScope.launch { scans.flush() }
    }
}

/** The process's [AppContainer]; the root composable provides it. */
val LocalAppContainer = staticCompositionLocalOf<AppContainer> { error("No AppContainer provided") }
