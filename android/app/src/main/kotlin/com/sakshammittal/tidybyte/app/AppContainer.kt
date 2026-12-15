package com.sakshammittal.tidybyte.app

import android.app.Application
import android.os.storage.StorageManager
import android.provider.MediaStore
import android.util.Log
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.preferencesDataStoreFile
import androidx.work.WorkManager
import com.sakshammittal.tidybyte.app.navigation.IdHandoff
import com.sakshammittal.tidybyte.app.navigation.SessionGate
import com.sakshammittal.tidybyte.core.analysis.DefaultAnalysisEngine
import com.sakshammittal.tidybyte.core.analysis.api.AnalysisEngine
import com.sakshammittal.tidybyte.core.analysis.quality.ReviewReasonAnalyzer
import com.sakshammittal.tidybyte.core.data.api.CleanupLedger
import com.sakshammittal.tidybyte.core.data.api.ScanRepository
import com.sakshammittal.tidybyte.core.data.db.TidyDatabase
import com.sakshammittal.tidybyte.core.data.guard.FingerprintAssetKeyGuard
import com.sakshammittal.tidybyte.core.data.journal.CompressionJournal
import com.sakshammittal.tidybyte.core.data.ledger.RoomCleanupLedger
import com.sakshammittal.tidybyte.core.data.prefs.Preferences
import com.sakshammittal.tidybyte.core.data.scan.DefaultScanRepository
import com.sakshammittal.tidybyte.core.data.scan.MotionReviewQueueStore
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
import com.sakshammittal.tidybyte.core.media.move.MovesState
import com.sakshammittal.tidybyte.core.media.mutation.MediaStoreMutations
import com.sakshammittal.tidybyte.core.media.store.MediaStoreRepository
import com.sakshammittal.tidybyte.core.media.thumbnail.LruThumbnailLoader
import com.sakshammittal.tidybyte.core.media.write.MediaWriter
import com.sakshammittal.tidybyte.core.work.compression.CompressionRunner
import com.sakshammittal.tidybyte.core.work.compression.CompressionWorker
import com.sakshammittal.tidybyte.core.work.compression.Encoder
import com.sakshammittal.tidybyte.feature.googlephotos.GooglePhotosBackend
import com.sakshammittal.tidybyte.feature.googlephotos.createGooglePhotosBackend
import com.sakshammittal.tidybyte.core.work.compression.MotionPhotoEncoder
import com.sakshammittal.tidybyte.core.work.reminder.ReminderScheduler
import com.sakshammittal.tidybyte.core.work.snapshot.SnapshotScheduler
import com.sakshammittal.tidybyte.core.work.snapshot.SnapshotWriter
import com.sakshammittal.tidybyte.core.work.snapshot.StatsManagerStorage
import androidx.glance.appwidget.updateAll
import com.sakshammittal.tidybyte.core.work.snapshot.WidgetSnapshotStore
import com.sakshammittal.tidybyte.widget.StorageWidget
import com.sakshammittal.tidybyte.core.media.delete.CleanupDeleteFlow
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * One per process. The first caller opens Room on a worker thread. Repositories are lazy so that an
 * unavailable database can be retried without leaving a DAO bound to a closed database.
 */
class AppContainer(private val app: Application, val consent: ConsentLauncher = ConsentLauncher()) {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val databaseBootstrap = DatabaseBootstrap(app)
    private val databaseStateFlow = MutableStateFlow(databaseBootstrap.open())
    val databaseState: StateFlow<DatabaseState> = databaseStateFlow.asStateFlow()
    val databaseAllowsDurableWrites: Boolean get() = databaseState.value.allowsDurableWrites
    val db: TidyDatabase
        get() = databaseBootstrap.database ?: error("Database is unavailable")

    val preferences: Preferences by lazy {
        Preferences(
            PreferenceDataStoreFactory.create(
                corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
                produceFile = { app.preferencesDataStoreFile("settings") },
            ),
        )
    }

    val savedScans: SavedScanStore by lazy { SavedScanStore(File(app.filesDir, "scans")) }

    val gate = SessionGate()
    val handoff = IdHandoff()

    val access: AccessRepository by lazy<AccessRepository> { AndroidAccessRepository(app) }

    // The guard reads media and media takes this monitor, so the monitor gets the guard through a provider.
    val changes: LibraryChangeSource by lazy<LibraryChangeSource> {
        MediaStoreChangeMonitor(app, preferences, { keyGuard }, access, appScope)
    }
    val media: MediaRepository by lazy<MediaRepository> { MediaStoreRepository(app, db.moves(), changes) }
    val motionReviewQueue by lazy {
        MotionReviewQueueStore(SavedScanStore(File(app.noBackupFilesDir, "motion-review")), media,
            access = { access.state.value.media }, mediaStoreVersion = { MediaStore.getVersion(app) },
        )
    }
    val thumbnails: ThumbnailLoader by lazy<ThumbnailLoader> { LruThumbnailLoader(app) }
    val mutations: MediaMutations by lazy<MediaMutations> {
        if (databaseAllowsDurableWrites) MediaStoreMutations(app, access, consent::launch, db.moves(), keyGuard, media)
        else DatabaseReadOnlyMediaMutations
    }
    val moves by lazy { MovesState(db.moves(), db.deck(), mutations) }
    val cleanupDelete by lazy { CleanupDeleteFlow(media, access, mutations, ledger) }
    val keyGuard: AssetKeyGuard by lazy<AssetKeyGuard> { FingerprintAssetKeyGuard(db.fingerprints(), media, access) }
    val analysis: AnalysisEngine by lazy<AnalysisEngine> { DefaultAnalysisEngine(app) }
    val reviewReasons: ReviewReasonAnalyzer by lazy { ReviewReasonAnalyzer(thumbnails, analysis, preferences.settings) }
    val scans: ScanRepository by lazy<ScanRepository> { DefaultScanRepository(appScope, savedScans, media, access) }
    val ledger: CleanupLedger by lazy {
        RoomCleanupLedger(db.ledger(), db.compression(), preferences, readOnly = !databaseAllowsDurableWrites)
    }
    val journal: CompressionJournal by lazy { CompressionJournal(db.compression(), db.fingerprints(), media, access) }
    val widgetSnapshots: WidgetSnapshotStore by lazy { WidgetSnapshotStore(SavedScanStore(File(app.filesDir, "widget"))) }

    val snapshotWriter: SnapshotWriter by lazy {
        SnapshotWriter(
            media, access, preferences, db.storage(), ledger, StatsManagerStorage(app), widgetSnapshots,
            onWidgetSnapshot = { StorageWidget().updateAll(app) },
        )
    }
    val snapshots: SnapshotScheduler by lazy { SnapshotScheduler(appScope, media, snapshotWriter, WorkManager.getInstance(app)) }

    /** True while an Activity is started. A compression batch starts and commits only while it is true. */
    val visible = MutableStateFlow(false)
    val compression: CompressionRunner by lazy {
        CompressionRunner(
            app.cacheDir, journal, db.compression(), MediaWriter(app), media, keyGuard, mutations, access, visible,
            { runCatching { app.getSystemService(StorageManager::class.java).getAllocatableBytes(StorageManager.UUID_DEFAULT) }.getOrDefault(0L) },
            appScope,
            enabled = { databaseAllowsDurableWrites },
            startWorker = { CompressionWorker.enqueue(WorkManager.getInstance(app)) },
        )
    }
    val motionEncoder: Encoder by lazy { MotionPhotoEncoder.forContext(app) }
    /** Null in the standard build, in a build with no client ID, and without Play services (PRD §8 Gate). */
    val googlePhotos: GooglePhotosBackend? by lazy { createGooglePhotosBackend(app) }
    val reminders: ReminderScheduler by lazy { ReminderScheduler(WorkManager.getInstance(app)) }

    private val retrying = AtomicBoolean(false)

    fun retryDatabase() {
        if (databaseState.value !is DatabaseState.Unavailable || !retrying.compareAndSet(false, true)) return
        appScope.launch(Dispatchers.Main.immediate) {
            try {
                val state = withContext(Dispatchers.IO) { databaseBootstrap.open() }
                databaseStateFlow.value = state
                if (visible.value && state !is DatabaseState.Unavailable) onResume()
            } finally {
                retrying.set(false)
            }
        }
    }

    private val journalSettled = AtomicBoolean(false)
    private val snapshotsStarted = AtomicBoolean(false)

    /**
     * Every resume: read the permissions again, then sync the library (the key guard re-maps first on a new
     * MediaStore version). The first resume with full access in a process also settles the compression journal.
     * No compression batch can run before that resume, so the journal sees only rows from a crashed run.
     * The first resume also starts the snapshot schedule; every resume writes the day's snapshot if it is missing.
     */
    fun onResume() {
        visible.value = true
        if (databaseState.value is DatabaseState.Unavailable) return
        access.refresh()
        if (snapshotsStarted.compareAndSet(false, true)) snapshots.start()
        appScope.launch {
            media.sync()
            if (databaseAllowsDurableWrites && access.state.value.media == MediaAccess.Full && journalSettled.compareAndSet(false, true)) {
                try {
                    compression.reconcile()
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    Log.w("AppContainer", "Journal reconcile failed; it runs again in the next process", e)
                }
            }
            snapshots.runDailyIfNeeded()
        }
    }

    /** The app went to the background: save every running scan's newest checkpoint. */
    fun onStop() {
        visible.value = false
        if (databaseState.value is DatabaseState.Unavailable) return
        appScope.launch { scans.flush() }
    }
}

/** The process's [AppContainer]; the root composable provides it. */
val LocalAppContainer = staticCompositionLocalOf<AppContainer> { error("No AppContainer provided") }
