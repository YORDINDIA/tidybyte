; From ios/scripts/perf: z3 batch-progress.smt2
; Expected: unsat, unsat, unsat, sat (old system 1, settled 0),
; sat (old on-screen 1, settled 0).
;
; CompressionBatchRunner.swift, CompressionSession.processItems: one new
; session (done=0), one call, serialized attempts and no reentrant progress
; mutation. Count array POSITIONS, even if ids repeat. n = ids.count.
; A settled position has received .done or a final-pass .later (including a
; definitive failure/skip). It need not have produced a copy.
; At an attempt-result boundary, u counts positions not yet dispatched to a
; final outcome or to the deferred queue. The current first-pass position
; stays in u until its result is handled. d counts unconsumed deferred
; POSITIONS, not the Swift array's count (that array is retained on pass 2).
; The complement n-u-d is therefore the number of settled positions.
;
; The two loops supply a position from u or d. The proof permits either pass
; whenever its source is nonempty; the actual traversal is a subset. Guards,
; yields, pass changes, waits, cancellation and stop leave both counts alone.
; No claim about termination, UIKit delivery, or independent caller state.
(set-logic QF_LIA)
(declare-const n Int)
(assert (<= 0 n 9223372036854775807)) ; Swift Int on supported devices
(declare-const u Int)
(declare-const d Int)
(declare-const reported Int)
(declare-const last-try Bool)

; Result tags: 0 = no accounting change (waitAndRetry, stop, or guard);
; 1 = later; 2 = done. Empty batches can take only a no-change step.
(declare-const result Int)
(assert (<= 0 result 2))
(assert (=> (> result 0) (> (ite last-try d u) 0)))

; Ownership on return from process(_:lastTry:), lines 149-180: first-pass
; later moves one position u->d; all other advancing results remove it from
; the active pass. On the final pass neither later nor done re-enqueues it.
(define-fun next-u () Int (- u (ite (and (not last-try) (> result 0)) 1 0)))
(define-fun next-d () Int
  (+ d (ite (and (not last-try) (= result 1)) 1 0)
       (ite (and last-try (> result 0)) (- 1) 0)))
; Independently encode the Swift report branch (lines 153-164). report writes
; self.done; the synchronous setPhase immediately publishes that same value.
; The offset==0 initial phase (172) publishes the session's starting zero.
(define-fun next-report () Int
  (+ reported (ite (or (= result 2) (and last-try (= result 1))) 1 0)))
(define-fun settled ((undispatched Int) (pending Int)) Int (- n undispatched pending))
(define-fun invariant ((undispatched Int) (pending Int) (progress Int)) Bool
  (and (>= undispatched 0) (>= pending 0) (<= (+ undispatched pending) n)
       (= progress (settled undispatched pending)) (<= 0 progress n)))

; Induction base, including an empty input.
(push)
(assert (not (invariant n 0 0)))
(check-sat)
(pop)

; Every actual step preserves the partition and reported count, and can
; advance monotonically by at most one. In particular done+1 fits Swift Int.
(assert (invariant u d reported))
(push)
(assert (or (not (invariant next-u next-d next-report))
            (< next-report reported) (> next-report (+ reported 1))))
(check-sat)
(pop)

; Reaching total is equivalent to exhausting BOTH first-pass and retry work.
; A stop can return early with either or both still outstanding.
(push)
(assert (distinct (= reported n) (and (= u 0) (= d 0))))
(check-sat)
(pop)

; d3cba50, CompressionBatchRunner.run: defer reported offset+1-deferred.count
; even when .stop broke out of the first attempt on a singleton.
(define-fun old-system () Int (- (+ (- n u) 1) next-d))
(define-fun actual-settled () Int (settled next-u next-d))
(push)
(assert (and (= n 1) (= u n) (not last-try) (= result 0)))
(assert (distinct old-system actual-settled))
(check-sat)
(get-value (old-system actual-settled))
(pop)

; The same revision published the next first-pass offset on screen. After a
; first .later in a two-position batch it displayed 1 before the second try,
; although one position is deferred and the other has never been attempted.
(define-fun old-on-screen () Int (- n next-u))
(push)
(assert (and (= n 2) (= u n) (not last-try) (= result 1)))
(assert (distinct old-on-screen actual-settled))
(check-sat)
(get-value (old-on-screen actual-settled))
(pop)
