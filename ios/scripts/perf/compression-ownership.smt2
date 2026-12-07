; CompressionSwap and CompressionJournal.resolveStrandedReplacement.
; The registry is keyed by the original asset. Consider any one original and
; arbitrary distinct Swift object/SwiftData row identities within this process.
; Weak-reference loads, registration, and removal are serialized on MainActor.
; Deallocation invalidates a weak reference. Reusing an address after deallocation
; does not revive an old Swift weak reference. "finish" here is endFinish, after
; any asynchronous cleanup, not the earlier claim of the finished flag.
(set-logic ALL)
(declare-datatypes () ((Event register begin-finish finish release prune)))
(declare-const event Event)
(declare-const target Int)
(declare-const observer Int)
(declare-const listed Bool)
(declare-const alive Bool)
(declare-const owns Bool)
; A witness owner models one real swap object. Pruning may drop nil weak
; references. The presence of other registered owners is unconstrained.
(define-fun invariant ((l Bool) (a Bool) (o Bool)) Bool (= o (and l a)))
(push)
(assert (not (invariant false false false)))
(check-sat)
(pop)
(assert (invariant listed alive owns))
(define-fun mine () Bool (= target observer))
(define-fun starts () Bool (and mine (= event register)))
(define-fun ends () Bool (and mine (= event finish)))
(define-fun dies () Bool (and mine (= event release)))
(define-fun cleans () Bool (or (= event register) (= event finish) (= event prune)))
(define-fun next-listed () Bool (or starts (and listed (not ends) (or alive (not cleans)))))
(define-fun next-alive () Bool (or starts (and alive (not dies))))
(define-fun next-owns () Bool (or starts (and owns (not ends) (not dies))))
(push)
(assert (not (invariant next-listed next-alive next-owns)))
(check-sat)
(pop)
; A sibling's registration, finish, release or pruning cannot unprotect
; any still-owned row; its nonnil registration still makes isLive true.
(push)
(assert (and owns (not mine) (not (and next-listed next-alive))))
(check-sat)
(pop)
; The old single-value registry loses an unfinished first owner when a
; second owner is registered and finishes. Neither event finishes the first.
(push)
(declare-const first Int)
(declare-const second Int)
(define-fun empty-slot () Int (- 1))
(assert (and (>= first 0) (>= second 0) (distinct first second)))
(define-fun old-after-second-starts () Int second)
(define-fun old-after-second-finishes () Int
  (ite (= old-after-second-starts second) empty-slot old-after-second-starts))
(assert (= old-after-second-finishes empty-slot))
(check-sat)
(get-value (first second old-after-second-finishes))
(pop)

; Terminal retry uses the swap's captured record. Inspect the path with a
; nonnil copy. The recheck occurs after any await and before the record mutation.
; Outcomes and copy IDs are independent of the weak registry.
(declare-datatypes () ((Outcome pending kept completed failed skipped)))
(declare-const rows (Array Int Outcome))
(declare-const copies (Array Int Int))
(declare-const row Int)
(declare-const sibling Int)
(declare-const captured-copy Int)
(declare-const absent Bool)
(declare-const removed Bool)
(declare-const result Outcome)
(assert (and (> captured-copy 0) (or (= result failed) (= result skipped))))
(define-fun eligible () Bool
  (or (= (select rows row) pending)
      (and absent (= result failed) (= (select rows row) kept))))
(define-fun settle () Bool
  (and eligible (or absent removed) (= (select copies row) captured-copy)))
(define-fun next-rows () (Array Int Outcome) (ite settle (store rows row result) rows))
(define-fun next-copies () (Array Int Int) (ite settle (store copies row 0) copies))
(push)
(assert (distinct row sibling))
(assert (or (distinct (select next-rows sibling) (select rows sibling))
            (distinct (select next-copies sibling) (select copies sibling))))
(check-sat)
(pop)
(push)
(assert (or (not eligible) (distinct (select copies row) captured-copy) (not (or absent removed))))
(assert (or (distinct rows next-rows) (distinct copies next-copies)))
(check-sat)
(pop)
; The historical pending-first lookup chooses a different attempt sharing
; the original; a missing copy on the kept row clears the sibling's live copy.
(push)
(assert (and (distinct row sibling) (= (select rows row) kept) (= (select rows sibling) pending)
             (= (select copies row) captured-copy) (> (select copies sibling) 0)
             (distinct captured-copy (select copies sibling)) absent (= result failed)))
(define-fun old-copies () (Array Int Int) (store copies sibling 0))
(assert (distinct (select old-copies sibling) (select next-copies sibling)))
(check-sat)
(get-value (row sibling captured-copy (select copies sibling)))
(pop)

; A successful preflight is not an atomic Photos operation. This stronger
; claim permits an external editor to remove the copy between the check and
; confirmed deletion of the original. No runtime lifetime guarantee follows.
(declare-const original-at-check Bool)
(declare-const copy-at-check Bool)
(declare-const external-removal Bool)
(declare-const delete-approved Bool)
(define-fun requested () Bool copy-at-check)
(define-fun copy-survives () Bool (and copy-at-check (not external-removal)))
(define-fun original-survives () Bool
  (and original-at-check (not (and requested delete-approved))))
(push)
(assert (and original-at-check (not external-removal)))
(assert (not (or original-survives copy-survives)))
(check-sat)
(pop)
(push)
(assert original-at-check)
(assert (not (or original-survives copy-survives)))
(check-sat)
(get-value (copy-at-check external-removal requested delete-approved))
(pop)
