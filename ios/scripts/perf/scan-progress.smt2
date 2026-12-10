; z3 scan-progress.smt2    Expected: unsat, unsat, unsat, sat, sat.
; PhotoCategorizationService.swift, scan(photoCount:startIndex:progress:checkpoint:classify:): the loop starts at the clamped
; cursor (line 110), samples cancellation at entry (112), awaits one classifier
; (114) and, on every tenth index, reports partial progress before awaiting its
; checkpoint (115–121). Only the final guard (123) may emit callback value 1.
; Assumes classifier/checkpoint calls return. Models the progress calls made by
; this function at its guard samples, including an initially empty suffix.
; A cancel racing AFTER the final sample is allowed; UI delivery is outside it.

(declare-const n Int)                       ; photos.count
(declare-const i Int)                       ; next index, inclusive
(assert (and (<= 0 i n) (<= n 9223372036854775807)))
(declare-const cancelled-at-entry Bool)
(declare-const cancel-in-photo Bool)        ; includes the optional Task.yield
(declare-const cancel-in-checkpoint Bool)
(declare-const cancel-before-final-sample Bool)
(define-fun enters () Bool (and (< i n) (not cancelled-at-entry)))
(define-fun checkpoint () Bool (and enters (= (mod i 10) 0)))
(define-fun partial () Bool (and checkpoint (< (+ i 1) n)))
(define-fun cancelled-after () Bool
  (or cancelled-at-entry (and enters cancel-in-photo)
      (and checkpoint cancel-in-checkpoint)))
(define-fun last () Bool (and enters (= (+ i 1) n)))
(define-fun at-final () Bool (or (= i n) last))
(define-fun final-eligible () Bool
  (and at-final (> n 0) (not (or cancelled-after cancel-before-final-sample))))

; Swift Float is IEEE binary32. The partial quotient may round to 1 even
; when its integer numerator is strictly smaller than its denominator.
(define-sort F () (_ FloatingPoint 8 24))
(define-fun one () F ((_ to_fp 8 24) #x3f800000))
(define-fun ceiling () F ((_ to_fp 8 24) #x3f7fffff)) ; Float(1).nextDown
(declare-const quotient F)                 ; arbitrary; all reachable quotients are finite
(define-fun interim () F (fp.min quotient ceiling))
(define-fun partial-ones () Int (ite (and partial (fp.eq interim one)) 1 0))
(define-fun final-ones () Int (ite final-eligible 1 0))

; Base: zero callbacks precede the clamped cursor. Inductive step: for ANY
; cursor, a loop body preserves the number of 1-valued callbacks so far, even
; when cancellation occurs during classification or the following checkpoint.
(push)
(assert (distinct partial-ones 0))
(check-sat)
(pop)

; Exit: an empty scan, a loop-entry early return, or cancellation observed by
; the final guard includes no new 1. Every earlier body preserves zero above.
(push)
(assert (or (= n 0) cancelled-after (and at-final cancel-before-final-sample)))
(assert (> (+ partial-ones final-ones) 0))
(check-sat)
(pop)

; Finishing a nonempty suffix uncancelled gives exactly one 1, including a
; resume at i=n. i advances by one after each returning body, and the function
; returns after this guard, so the guard executes at most once per invocation.
(push)
(assert (and at-final (> n 0) (not cancelled-after) (not cancel-before-final-sample)))
(assert (distinct (+ partial-ones final-ones) 1))
(check-sat)
(pop)

; Historical a9edaed: index 0 of a singleton emits 1 before its checkpoint
; cancels the task. The outer cancellation check cannot recall this sample.
(push)
(assert (and (= i 0) (= n 1) (not cancelled-at-entry) cancel-in-checkpoint))
(assert (and checkpoint (fp.eq (fp.div RNE one one) one) (not final-eligible)))
(check-sat)
(pop)

; The intermediate condition i+1<n alone also fails on this real Swift Int
; input: 16,777,231 and 16,777,232 round to the same binary32 operand.
(define-fun f32 ((v (_ BitVec 64))) F ((_ to_fp_unsigned 8 24) RNE v))
(push)
(assert (and (= i 16777230) (= n 16777232) (not cancelled-at-entry)))
(assert (and partial (fp.eq (fp.div RNE (f32 (_ bv16777231 64)) (f32 (_ bv16777232 64))) one)))
(check-sat)
(pop)
