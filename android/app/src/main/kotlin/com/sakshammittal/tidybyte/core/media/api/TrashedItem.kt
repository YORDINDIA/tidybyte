package com.sakshammittal.tidybyte.core.media.api

/** A trashed photo or video. [expiresAtSec] is `DATE_EXPIRES` in epoch seconds, or null when the row has none. */
data class TrashedItem(val item: MediaItem, val expiresAtSec: Long?)
