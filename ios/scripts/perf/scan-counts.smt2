; CleanupTool.swift, ScanResults. Capture precedes the scan's first await.
; MainActor serializes each transition. Counts are callback inputs; epochs
; and revisions stay within the Swift Int range. No in-process test reset.
(declare-sort Tool 0)
(declare-datatypes () ((Badge empty (scan (scan-count Int) (scan-rev Int))
                                    (live (list-count Int) (list-rev Int)))
                       (Event publish-list finish-scan notify invalidate permission)))
(define-fun revision ((b Badge)) Int
  (ite ((_ is live) b) (list-rev b) (ite ((_ is scan) b) (scan-rev b) 0)))
(declare-const watched Tool)
(declare-const writer Tool)
(declare-const event Event)
(declare-const generation Int)
(declare-const last-generation Int)
(declare-const epoch Int)
(declare-const badge Badge)
(declare-const count Int)
(declare-const writer-epoch Int)
(declare-const writer-revision Int)
(define-fun changed () Bool
  (or (= event permission) (= event invalidate)
      (and (= event notify) (distinct generation last-generation))))
(define-fun after-epoch () Int (ite changed (+ epoch 1) epoch))
(define-fun accepts ((start Int) (rev Int) (now Int) (b Badge)) Bool
  (and (= start now) (= rev (revision b))))
(define-fun after ((key Tool) (b Badge)) Badge
  (ite (= event permission) empty
  (ite changed (ite ((_ is live) b) b empty)
  (ite (or (distinct key writer) (= event notify)) b
  (ite (= event publish-list) (live count (+ (revision b) 1))
       (ite (accepts writer-epoch writer-revision epoch b)
            (scan count writer-revision) b))))))

; Ghost counters count invalidations and live publications for the watched
; tool since its capture. They also count equal-valued republications.
(declare-const captured-epoch Int)
(declare-const captured-revision Int)
(declare-const invalidations Int)
(declare-const edits Int)
(define-fun history ((e Int) (b Badge) (i Int) (n Int)) Bool
  (and (>= i 0) (>= n 0) (= e (+ captured-epoch i))
       (=> (= i 0) (= (revision b) (+ captured-revision n)))))

(push)
(assert (= captured-revision (revision badge)))
(assert (not (history captured-epoch badge 0 0)))
(check-sat)
(pop)

(assert (history epoch badge invalidations edits))
(push)
(assert (not (history after-epoch (after watched badge)
                      (+ invalidations (ite changed 1 0))
                      (+ edits (ite (and (= writer watched) (= event publish-list)) 1 0)))))
(check-sat)
(pop)

; At delivery a captured scan publishes exactly when no invalidation and no
; same-tool live update intervened; an accepted scan keeps the live revision.
(push)
(assert (and (= event finish-scan) (= writer watched)
             (= writer-epoch captured-epoch) (= writer-revision captured-revision)))
(define-fun fresh () Bool (and (= invalidations 0) (= edits 0)))
(assert (or (distinct (accepts captured-epoch captured-revision epoch badge) fresh)
            (distinct (after watched badge) (ite fresh (scan count captured-revision) badge))))
(check-sat)
(pop)

; Tool-local publications cannot change another badge, even if its count and
; revision equal the writer's. Re-delivery of the last generation is a no-op.
(push)
(assert (or (and (distinct watched writer) (or (= event publish-list) (= event finish-scan)))
            (and (= event notify) (= generation last-generation))))
(assert (or (distinct (after watched badge) badge) (distinct after-epoch epoch)))
(check-sat)
(pop)

; Both libraries had five items, then the app deleted one and published four.
; One new generation can report that deletion alone, or coalesce it with an
; external insertion. The generation callback supplies no changed IDs or cause.
; A deterministic estimator receives the same prior state and notification in
; both histories. Other tools and all earlier observations can be identical.
(declare-fun estimate (Int Int Int Badge) Int)
(define-fun inferred () Int (estimate epoch last-generation generation badge))
(declare-const external-insertions Int)
(define-fun actual-own () Int 4)
(define-fun actual-coalesced () Int (+ actual-own external-insertions))
(push)
(assert (and (= event notify) (= generation 8) (= last-generation 7)
             (= badge (live 4 1)) (= external-insertions 1)))
(assert (and (= (after watched badge) (live 4 1)) (distinct actual-own actual-coalesced)))
(check-sat)
(get-value (generation (after watched badge) actual-own actual-coalesced))
(assert (and (= inferred actual-own) (= inferred actual-coalesced)))
(check-sat)
(pop)
