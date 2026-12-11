package com.sakshammittal.tidybyte.core.data.guard

import com.sakshammittal.tidybyte.core.data.db.AssetFingerprint
import com.sakshammittal.tidybyte.core.data.db.FingerprintDao
import com.sakshammittal.tidybyte.core.media.api.AccessRepository
import com.sakshammittal.tidybyte.core.media.api.AssetKeyGuard
import com.sakshammittal.tidybyte.core.media.api.MediaAccess
import com.sakshammittal.tidybyte.core.media.api.MediaItem
import com.sakshammittal.tidybyte.core.media.api.MediaQueries
import com.sakshammittal.tidybyte.core.media.api.MediaRepository
import com.sakshammittal.tidybyte.core.media.api.RemapResult

/** The keys of [items] that still match their stored fingerprint: [AssetKeyGuard.verify] and the compression journal. */
internal suspend fun FingerprintDao.verifiedKeys(items: Collection<MediaItem>): Set<String> {
    val stored = get(items.map { it.key }).associateBy { it.assetKey }
    return items.filter { stored[it.key] == AssetFingerprint.of(it) }.mapTo(HashSet()) { it.key }
}

/** [AssetKeyGuard] on `asset_fingerprint` (PRD §1.1). */
class FingerprintAssetKeyGuard(
    private val dao: FingerprintDao,
    private val media: MediaRepository,
    private val access: AccessRepository,
) : AssetKeyGuard {
    override suspend fun verify(items: Collection<MediaItem>): Set<String> = dao.verifiedKeys(items)

    /**
     * Keeps a key that still matches, moves a key to the one current item with its fingerprint, and drops it
     * when no item or more than one item has that fingerprint. Without full access, or with an empty library,
     * an unseen key is not a deleted key. Detached volumes and incomplete scans are inconclusive as well (SAFE-17).
     */
    override suspend fun onVersionChanged(): RemapResult {
        if (access.state.value.media != MediaAccess.Full) return RemapResult(0, 0, skipped = true)
        val stored = dao.all()
        val current = media.queryForReconciliation(MediaQueries.all, stored.map { it.assetKey })
        if (current.isNullOrEmpty()) return RemapResult(0, 0, skipped = true)
        val byKey = current.associateBy { it.key }
        val byPrint = current.groupBy { print(AssetFingerprint.of(it)) }

        val kept = HashSet<String>()
        val moves = HashMap<String, String>()
        val dropped = ArrayList<String>()
        for (row in stored) {
            val item = byKey[row.assetKey]
            val candidates = byPrint[print(row)].orEmpty()
            when {
                item != null && AssetFingerprint.of(item) == row -> kept += row.assetKey
                candidates.size == 1 -> moves[row.assetKey] = candidates.single().key
                else -> dropped += row.assetKey
            }
        }
        // remap needs one-to-one: a target that a kept key or a second moved key also claims is ambiguous.
        val claims = moves.values.groupingBy { it }.eachCount()
        val ambiguous = moves.filterValues { it in kept || claims.getValue(it) > 1 }.keys
        dropped += ambiguous
        moves -= ambiguous

        if (access.state.value.media != MediaAccess.Full || dao.all().toSet() != stored.toSet()) {
            return RemapResult(0, 0, skipped = true)
        }
        dao.remap(moves, dropped)
        return RemapResult(remapped = moves.size, dropped = dropped.size)
    }

    /** The fingerprint without its key, so the same file under another `_ID` compares equal. */
    private fun print(row: AssetFingerprint) = row.copy(assetKey = "")
}
