; z3 ios/scripts/perf/resource-file.smt2
; Expected: unsat, unsat, unsat, unsat, unsat, sat, sat.
;
; PhotoLibraryService.swift, ResourceCache. Consider one captured file snapshot
; or one fetch stamp held open for an arbitrary asset. Capture reads tick under
; lock. The snapshot has value semantics. When saveOnce publishes, staging has
; succeeded and rename atomically replaces the destination on the same filesystem.
; fileLock serializes this instance's file saves and removeAll's unlink. The
; tick comparison and rename hold lock continuously, so no resource eviction
; can linearize between them. Assume one owner for the path, successful file
; operations where stated, finite traces, and no Swift Int overflow.
;
; An effective trim removes keys present in entries but absent from retainOnly's
; input. A nonempty explicit removal also invalidates requested keys that were
; already absent. Neither an empty trim nor an empty removal advances tick.
; A clear advances tick and sets clearedAt. Each batch advances tick once.
; Unrelated evictions conservatively invalidate a file snapshot. Reads, new
; entries and markAllStale do not advance tick: ordinary additions/refreshes
; may be included in a later save. This is about what a save may newly publish:
; a previously published file can still contain an eviction until a save/clear.
; No claim about eventual writes, crash durability, stale facts returned to an
; already-running caller, a fetch begun after an eviction, or a future re-add.

(set-logic QF_LIA)
(declare-const captured Int)
(assert (<= 0 captured 9223372036854775807))
(declare-const tick Int)
(declare-const clear-at Int)
(declare-const removed-at Int) ; removedAt[asset, default: 0]
(declare-const batches Int)    ; count of tick-advancing events since capture
(declare-const evicted Bool)   ; this asset invalidated at least once since capture
(define-fun blocks-fetch ((c Int) (r Int)) Bool
  (or (> c captured) (> r captured)))
(define-fun inv ((t Int) (c Int) (r Int) (n Int) (own Bool)) Bool
  (and (<= 0 c t) (<= 0 r t) (>= n 0) (= t (+ captured n))
       (=> own (> n 0)) (= own (blocks-fetch c r))))

; At capture, retained per-id markers and the latest clear are both <= tick.
(push)
(assert (and (<= 0 clear-at captured) (<= 0 removed-at captured)))
(assert (not (inv captured clear-at removed-at 0 false)))
(check-sat)
(pop)

; 0 = other operation; 1 = explicit removal; 2 = trim; 3 = clear.
; target-listed means membership of this id in remove's argument, or in
; entries.keys minus retainOnly's argument. Both use removeLocked on that list.
(declare-const op Int)
(assert (<= 0 op 3))
(declare-const target-listed Bool)
(declare-const list-nonempty Bool)
(assert (=> target-listed list-nonempty))
(define-fun removing-list () Bool (and (or (= op 1) (= op 2)) list-nonempty))
(define-fun changing () Bool (or (= op 3) removing-list))
(define-fun removing-target () Bool (and removing-list target-listed))
(define-fun next-tick () Int (ite changing (+ tick 1) tick))
(assert (<= next-tick 9223372036854775807))
(define-fun next-clear () Int (ite (= op 3) next-tick clear-at))
(define-fun marker () Int
  (ite (= op 3) 0 (ite removing-target next-tick removed-at)))

; pruneRemovals can forget a marker <= the oldest open stamp. While this
; fetch is open, oldest <= captured. Permit discarding any such old marker,
; including on a stutter. This overapproximates pruning and concurrent releases.
(declare-const oldest Int)
(declare-const prune Bool)
(assert (<= 0 oldest captured))
(define-fun next-marker () Int (ite (and prune (<= marker oldest)) 0 marker))
(define-fun next-batches () Int (+ batches (ite changing 1 0)))
(define-fun next-evicted () Bool (or evicted (= op 3) removing-target))
(assert (inv tick clear-at removed-at batches evicted))

(push)
(assert (not (inv next-tick next-clear next-marker next-batches next-evicted)))
(check-sat)
(pop)

; On successful staging, the file publication guard at the atomic rename.
; An accepted snapshot cannot cross even an unrelated nonempty removal/trim.
; This guard uses only tick: the file claim does not require an open fetch.
(define-fun may-publish () Bool (= tick captured))
(push)
(assert (or (distinct may-publish (= batches 0)) (and may-publish evicted)))
(check-sat)
(pop)

; Model the destination at this save attempt. A failed stage or rename leaves
; the previous file visible. A successful rename replaces it with the immutable
; snapshot. If the old destination lacks this asset, an image taken before its
; eviction cannot introduce it. A destination already containing the asset may
; remain unchanged (e.g. when retries run out).
(declare-const staged Bool)
(declare-const rename-succeeds Bool)
(declare-const disk-has-id Bool)
(declare-const snapshot-has-id Bool)
(define-fun file-after ((guard-ok Bool)) Bool
  (ite (and staged guard-ok rename-succeeds) snapshot-has-id disk-has-id))
(push)
(assert (and evicted (not disk-has-id) (file-after may-publish)))
(check-sat)
(pop)

; Independently, resources(...stamp:orRead:) can install a completed read iff
; this fetch has crossed neither a clear nor any eviction of this very asset.
(define-fun may-install () Bool (and (<= clear-at captured) (<= removed-at captured)))
(push)
(assert (distinct may-install (not evicted)))
(check-sat)
(pop)

; 45f8e8f: the old file writer checked tick, released lock, then atomically
; wrote the old snapshot. A one-id explicit removal in that gap let it
; replace the destination with the evicted record. The fixed guard, evaluated
; at replacement, rejects the same schedule.
(push)
(assert (and (= captured 0) (= batches 0) (= op 1) target-listed))
(assert (and snapshot-has-id (not disk-has-id) next-evicted))
(assert (and (file-after may-publish) (not (file-after (= next-tick captured)))))
(check-sat)
(get-value (captured next-tick may-publish next-evicted))
(pop)

; 45f8e8f: retainOnly filtered entries and set dirty, with neither a tick nor a
; per-id removal marker. Trim an existing snapshotted asset. The old file guard
; would still admit that image; the old fetch guard would also reinstall it.
(define-fun old-trim-tick () Int tick)
(define-fun old-trim-marker () Int removed-at)
(push)
(assert (and (= captured 0) (= batches 0) (= op 2) target-listed))
(assert (and snapshot-has-id (not disk-has-id) (file-after (= old-trim-tick captured))
             (<= clear-at captured) (<= old-trim-marker captured)
             next-evicted (distinct next-tick captured) (blocks-fetch next-clear next-marker)))
(check-sat)
(get-value (old-trim-tick old-trim-marker next-tick next-marker))
(pop)
