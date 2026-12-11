package com.sakshammittal.tidybyte.feature.googlephotos

import android.content.Intent
import android.content.IntentSender
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.sakshammittal.tidybyte.core.analysis.api.AnalysisEngine
import com.sakshammittal.tidybyte.core.data.prefs.AppSettings
import com.sakshammittal.tidybyte.feature.googlephotos.api.GooglePhotosError
import com.sakshammittal.tidybyte.feature.googlephotos.api.StorageQuota
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

sealed interface GooglePhotosPhase {
    data object Idle : GooglePhotosPhase
    data object WaitingForPick : GooglePhotosPhase
    data class Scanning(val progress: Float) : GooglePhotosPhase
}

/** The error the screen shows as a banner with a retry. */
enum class GooglePhotosNotice { NoNetwork, SessionEnded, PickerTimeout, NoPickerLink, SignOutFailed, Failed }

/**
 * What the Google Photos screen shows. [hidden] holds the items the user marked as deleted, and [selected] the items
 * the user picked, both for this session only, as iOS does. [consent] is the sender for the Google consent sheet.
 */
data class GooglePhotosState(
    val signedIn: Boolean = false,
    val phase: GooglePhotosPhase = GooglePhotosPhase.Idle,
    val quota: StorageQuota? = null,
    val quotaLoading: Boolean = false,
    val quotaFailed: Boolean = false,
    val result: CloudScanResult? = null,
    val selected: Set<String> = emptySet(),
    val hidden: Set<String> = emptySet(),
    val notice: GooglePhotosNotice? = null,
    val consent: IntentSender? = null,
)

/**
 * The Google Photos flow of PRD §8. Every network call runs inside [run] or [loadQuota], which check the session
 * [generation]: sign-out bumps it, so a late result from the old account cannot land (iOS `sessionGeneration`).
 * A 401 asks the backend for a fresh token once, then retries the call (AND-46). The backend holds one account for
 * the whole app, so the app keeps one instance for Cleanup, Storage and Settings (iOS `GooglePhotosViewModel.shared`).
 * [cpu] runs the scan's image math.
 */
class GooglePhotosViewModel(
    private val backend: GooglePhotosBackend,
    analysis: AnalysisEngine,
    private val settings: Flow<AppSettings>,
    cpu: CoroutineDispatcher = Dispatchers.Default,
) : ViewModel() {
    private val scanner = GooglePhotosScanner(backend, analysis, cpu)
    private val picker = GooglePhotosPicker(backend)
    private val _state = MutableStateFlow(GooglePhotosState())
    val state: StateFlow<GooglePhotosState> = _state.asStateFlow()

    private var generation = 0
    private var work: Job? = null
    private var retryAction: (() -> Unit)? = null

    fun signIn() {
        run(::signIn) {
            when (val step = backend.authorize()) {
                AuthStep.SignedIn -> onSignedIn()
                is AuthStep.NeedsConsent -> _state.update { it.copy(consent = step.sender) }
            }
        }
    }

    /** The screen launched the consent sheet. Clearing the sender keeps a recreated screen from launching it again. */
    fun consentLaunched() {
        _state.update { it.copy(consent = null) }
    }

    /** The consent sheet returned. [data] is null when the user closed it. */
    fun onConsentResult(data: Intent?) {
        _state.update { it.copy(consent = null) }
        run(::signIn) {
            backend.completeAuthorize(data)
            onSignedIn()
        }
    }

    fun signOut() {
        generation++
        work?.cancel()
        work = null
        // The bumped generation drops any quota load in flight, so nothing else clears its loading flag.
        _state.update { it.copy(phase = GooglePhotosPhase.Idle, notice = null, quotaLoading = false) }
        viewModelScope.launch {
            try {
                backend.signOut()
                clearAccount()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                retryAction = ::signOut
                // The account stays signed in, so a missing quota offers its own Try again.
                _state.update { it.copy(notice = GooglePhotosNotice.SignOutFailed, quotaFailed = it.quota == null) }
            }
        }
    }

    fun loadQuota() {
        if (!_state.value.signedIn) return
        val gen = generation
        _state.update { it.copy(quotaLoading = true, quotaFailed = false) }
        viewModelScope.launch {
            try {
                val quota = reauthorizeOnce { backend.quota() }
                if (gen == generation) _state.update { it.copy(quota = quota, quotaLoading = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (gen != generation) return@launch
                if (e is GooglePhotosError.Unauthorized || e is GooglePhotosError.SignedOut) {
                    fail(e, ::loadQuota)
                } else {
                    _state.update { it.copy(quotaLoading = false, quotaFailed = true) }
                }
            }
        }
    }

    /** Opens the picker, waits for the pick, lists the items, then scans them (PRD §8 steps 2-7). */
    fun pickAndScan() {
        if (work?.isActive == true) return
        val gen = generation
        _state.update { it.copy(phase = GooglePhotosPhase.WaitingForPick, notice = null) }
        work = run(::pickAndScan) {
            val session = reauthorizeOnce { backend.createSession() }
            backend.openPicker(session.pickerUri + "/autoclose")
            // awaitPick closes the session itself when it fails, so only the listing needs the finally.
            picker.awaitPick(session)
            val items = try {
                reauthorizeOnce { backend.listItems(session.id) }
            } finally {
                picker.closeSession(session.id)
            }
            _state.update { if (gen == generation) it.copy(phase = GooglePhotosPhase.Scanning(0f)) else it }
            val config = settings.first()
            val scan = reauthorizeOnce {
                scanner.scan(items, config.blurSensitivity, config.largeFileThresholdBytes) { progress ->
                    _state.update { if (gen == generation) it.copy(phase = GooglePhotosPhase.Scanning(progress)) else it }
                }
            }
            if (gen != generation) return@run
            _state.update {
                it.copy(phase = GooglePhotosPhase.Idle, result = scan, selected = emptySet(), hidden = emptySet())
            }
            loadQuota()
        }
    }

    fun cancelPick() {
        work?.cancel()
        work = null
        _state.update { it.copy(phase = GooglePhotosPhase.Idle) }
    }

    fun retry() {
        retryAction?.invoke()
    }

    fun toggle(id: String) {
        val selected = _state.value.selected
        setSelected(if (id in selected) selected - id else selected + id)
    }

    fun selectAll(ids: List<String>) {
        val hidden = _state.value.hidden
        setSelected(_state.value.selected + ids.filterNot { it in hidden })
    }

    /** Selects every extra copy in the duplicate and similar groups. The best shown copy stays unselected. */
    fun selectExtras() {
        val result = _state.value.result ?: return
        setSelected(_state.value.selected + extraIds(result.duplicateGroups + result.similarGroups, _state.value.hidden))
    }

    fun deselectAll() = setSelected(emptySet())

    /** The user deleted the selected items in Google Photos. They leave the results for this session. */
    fun markSelectedDone() {
        _state.update { it.copy(hidden = it.hidden + it.selected) }
        deselectAll()
    }

    /** Runs [block] for the current session. A failure is shown only while the session is still current. */
    private fun run(retry: () -> Unit, block: suspend () -> Unit): Job {
        val gen = generation
        return viewModelScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (gen == generation) fail(e, retry)
            }
        }
    }

    private fun fail(e: Exception, retry: () -> Unit) {
        if (e is GooglePhotosError.ConsentCancelled) {
            _state.update { it.copy(phase = GooglePhotosPhase.Idle, consent = null) }
            return
        }
        if (e is GooglePhotosError.Unauthorized || e is GooglePhotosError.SignedOut) {
            clearAccount()
            retryAction = ::signIn
        } else {
            retryAction = retry
        }
        _state.update { it.copy(phase = GooglePhotosPhase.Idle, notice = e.toNotice()) }
    }

    private fun onSignedIn() {
        _state.update { it.copy(signedIn = true, consent = null, notice = null) }
        loadQuota()
    }

    /** Calls [block]. On a 401 it asks the backend for a fresh token once, then calls [block] again. */
    private suspend fun <T> reauthorizeOnce(block: suspend () -> T): T = try {
        block()
    } catch (e: GooglePhotosError.Unauthorized) {
        when (backend.authorize()) {
            AuthStep.SignedIn -> block()
            is AuthStep.NeedsConsent -> throw GooglePhotosError.SignedOut
        }
    }

    private fun setSelected(selected: Set<String>) {
        _state.update { it.copy(selected = selected) }
    }

    /**
     * Drops everything that belongs to the signed-in account. Sign-out and a lost session both use it. It also retires
     * the account's requests, so a pick or quota load still in flight cannot land on the signed-out screen (iOS
     * `retireAccountRequests`).
     */
    private fun clearAccount() {
        generation++
        work?.cancel()
        work = null
        _state.value = GooglePhotosState()
    }
}

private fun Exception.toNotice(): GooglePhotosNotice = when (this) {
    is GooglePhotosError.NoNetwork -> GooglePhotosNotice.NoNetwork
    is GooglePhotosError.Unauthorized, is GooglePhotosError.SignedOut -> GooglePhotosNotice.SessionEnded
    is GooglePhotosError.PickerTimeout -> GooglePhotosNotice.PickerTimeout
    is GooglePhotosError.NoPickerLink -> GooglePhotosNotice.NoPickerLink
    else -> GooglePhotosNotice.Failed
}
