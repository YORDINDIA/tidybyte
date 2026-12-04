package com.sakshammittal.tidybyte.fakes

import com.sakshammittal.tidybyte.core.media.api.AccessRepository
import com.sakshammittal.tidybyte.core.media.api.AccessState
import com.sakshammittal.tidybyte.core.media.api.MediaAccess
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Permission state that a test sets directly through [current]. */
class FakeAccessRepository(
    initial: AccessState = AccessState(MediaAccess.Full, canManageMedia = false, canNotify = false),
) : AccessRepository {
    val current = MutableStateFlow(initial)
    var refreshCalls = 0
        private set

    override val state: StateFlow<AccessState> = current
    override val mediaPermissions = listOf("android.permission.READ_MEDIA_IMAGES", "android.permission.READ_MEDIA_VIDEO")

    override fun refresh() {
        refreshCalls++
    }
}
