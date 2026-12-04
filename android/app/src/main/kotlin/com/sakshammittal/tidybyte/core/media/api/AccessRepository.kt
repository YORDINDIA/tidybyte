package com.sakshammittal.tidybyte.core.media.api

import kotlinx.coroutines.flow.StateFlow

/** Read access to the library. `Partial` = API 34+ `READ_MEDIA_VISUAL_USER_SELECTED` only. */
enum class MediaAccess { None, Partial, Full }

/** Permission state. `canManageMedia` = `MediaStore.canManageMedia` (API 31+), which skips write and trash dialogs. */
data class AccessState(val media: MediaAccess, val canManageMedia: Boolean, val canNotify: Boolean)

/** Permission state for the whole app. Call [refresh] on every resume and after every permission result. */
interface AccessRepository {
    val state: StateFlow<AccessState>

    /** The read permissions to request on this API level (PRD §1.4), with `ACCESS_MEDIA_LOCATION`. */
    val mediaPermissions: List<String>

    fun refresh()
}
