package com.sakshammittal.tidybyte.fakes

import com.sakshammittal.tidybyte.core.data.db.AssetFingerprint
import com.sakshammittal.tidybyte.core.media.api.AssetKeyGuard
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.RemapResult

/** Verifies against [stored]. A key with no stored fingerprint does not match, like the contract says. */
class FakeAssetKeyGuard : AssetKeyGuard {
    val stored = mutableMapOf<String, AssetFingerprint>()
    /** What [onVersionChanged] returns. Set `skipped = true` to test a change source that must not save the version. */
    var remapResult = RemapResult(remapped = 0, dropped = 0)

    fun store(vararg items: MediaItem) = items.forEach { stored[it.key] = AssetFingerprint.of(it) }

    override suspend fun verify(items: Collection<MediaItem>): Set<String> =
        items.filter { stored[it.key] == AssetFingerprint.of(it) }.map { it.key }.toSet()

    override suspend fun onVersionChanged() = remapResult
}
