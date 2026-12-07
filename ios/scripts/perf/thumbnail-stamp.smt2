; z3 thumbnail-stamp.smt2     Expected: unsat, unsat, unsat, sat.
; ImageCache.swift: a guarded write with a stamp captured for the same asset
; succeeds iff no global flush or eviction of that asset linearized since capture.
; Each actor method involved is synchronous. Arbitrary other loads, writes,
; individual key removals, and NSCache evictions do not change either counter.
; This proves admission at the actor, assuming Swift Int increments return
; (overflow traps). PhotoKit edits before their invalidation reaches the actor,
; underlying image content, unguarded writes and later UI display are outside it.

(declare-sort Asset 0)
(define-sort Versions () (Array Asset Int))
(declare-const asset Asset)
(declare-const initial-generation Int)
(declare-const initial-versions Versions)
(define-fun initial-version () Int (select initial-versions asset))

; The two integer witnesses count events, independently of the stored counters:
; flushes since capture, and own evictions since capture or the most recent flush.
(define-fun invariant ((generation Int) (versions Versions) (flushes Int) (edits Int)) Bool
  (and (>= flushes 0) (>= edits 0)
       (= generation (+ initial-generation flushes))
       (= (select versions asset) (ite (= flushes 0) (+ initial-version edits) edits))))

; Base case: stamp(for:) reads the counters at the same actor turn.
(push)
(assert (not (invariant initial-generation initial-versions 0 0)))
(check-sat)
(pop)

(declare-const generation Int)
(declare-const versions Versions)
(declare-const flushes Int)
(declare-const edits Int)
(assert (invariant generation versions flushes edits))

; Step: stutter, removeAllVariants(of: edited), or removeAll().
(declare-datatypes () ((Event stutter evict flush)))
(declare-const event Event)
(declare-const edited Asset)
(define-fun next-generation () Int (ite (= event flush) (+ generation 1) generation))
(define-fun next-versions () Versions
  (ite (= event flush) ((as const Versions) 0)
    (ite (= event evict) (store versions edited (+ (select versions edited) 1)) versions)))
(define-fun next-flushes () Int (ite (= event flush) (+ flushes 1) flushes))
(define-fun next-edits () Int
  (ite (= event flush) 0
    (ite (and (= event evict) (= edited asset)) (+ edits 1) edits)))
(push)
(assert (not (invariant next-generation next-versions next-flushes next-edits)))
(check-sat)
(pop)

; Base and step cover every finite trace. This is setImage(...ifStamp:)'s guard.
(define-fun admitted () Bool
  (and (= generation initial-generation) (= (select versions asset) initial-version)))
(push)
(assert (not (= admitted (and (= flushes 0) (= edits 0)))))
(check-sat)
(pop)

; If the generation comparison were dropped, this concrete one-step flush would
; admit the old stamp when the dictionary forgets its zero-version entry.
(assert (= initial-generation 0))
(assert (= initial-version 0))
(assert (= flushes 0))
(assert (= edits 0))
(assert (= event flush))
(assert (= (select next-versions asset) initial-version))
(assert (distinct next-generation initial-generation))
(check-sat)
