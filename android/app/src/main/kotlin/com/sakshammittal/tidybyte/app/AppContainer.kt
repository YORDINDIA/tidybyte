package com.sakshammittal.tidybyte.app

import android.app.Application
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.preferencesDataStoreFile
import com.sakshammittal.tidybyte.app.navigation.IdHandoff
import com.sakshammittal.tidybyte.app.navigation.SessionGate
import com.sakshammittal.tidybyte.core.analysis.api.AnalysisEngine
import com.sakshammittal.tidybyte.core.data.api.CleanupLedger
import com.sakshammittal.tidybyte.core.data.api.ScanRepository
import com.sakshammittal.tidybyte.core.data.db.TidyDatabase
import com.sakshammittal.tidybyte.core.data.ledger.RoomCleanupLedger
import com.sakshammittal.tidybyte.core.data.prefs.Preferences
import com.sakshammittal.tidybyte.core.data.scan.SavedScanStore
import com.sakshammittal.tidybyte.core.media.api.AccessRepository
import com.sakshammittal.tidybyte.core.media.api.AssetKeyGuard
import com.sakshammittal.tidybyte.core.media.api.MediaMutations
import com.sakshammittal.tidybyte.core.media.api.MediaRepository
import com.sakshammittal.tidybyte.core.media.api.ThumbnailLoader
import com.sakshammittal.tidybyte.core.media.access.AndroidAccessRepository
import com.sakshammittal.tidybyte.core.media.consent.ConsentLauncher
import com.sakshammittal.tidybyte.core.media.mutation.MediaStoreMutations
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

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

    // shortcut: Wave 1 implementations. The placeholder screens never read these; replace each error() with its class.
    val access: AccessRepository by lazy<AccessRepository> { AndroidAccessRepository(app) }
    val media: MediaRepository by lazy<MediaRepository> { error("Wave 1: MediaStoreRepository") }
    val thumbnails: ThumbnailLoader by lazy<ThumbnailLoader> { error("Wave 1: ThumbnailLoader implementation") }
    val mutations: MediaMutations by lazy<MediaMutations> { MediaStoreMutations(app, access, consent::launch) }
    val keyGuard: AssetKeyGuard by lazy<AssetKeyGuard> { error("Wave 1: AssetKeyGuard implementation") }
    val analysis: AnalysisEngine by lazy<AnalysisEngine> { error("Wave 1: AnalysisEngine implementation") }
    val scans: ScanRepository by lazy<ScanRepository> { error("Wave 1: ScanRepository implementation") }
    val ledger: CleanupLedger by lazy<CleanupLedger> { RoomCleanupLedger(db.ledger(), db.compression(), preferences) }
}

/** The process's [AppContainer]; the root composable provides it. */
val LocalAppContainer = staticCompositionLocalOf<AppContainer> { error("No AppContainer provided") }
