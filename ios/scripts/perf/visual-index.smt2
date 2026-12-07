; z3 visual-index.smt2
; All three counterexample searches must return unsat.
; VisualPreFilter.CandidateIndex indexes seven disjoint chunks of nine bits.
; A pair's difference mask is lhs XOR rhs; bit 63 lies outside the chunks.

(define-fun bit-count-9 ((x (_ BitVec 9))) Int
  (+ (ite (= ((_ extract 0 0) x) #b1) 1 0)
     (ite (= ((_ extract 1 1) x) #b1) 1 0)
     (ite (= ((_ extract 2 2) x) #b1) 1 0)
     (ite (= ((_ extract 3 3) x) #b1) 1 0)
     (ite (= ((_ extract 4 4) x) #b1) 1 0)
     (ite (= ((_ extract 5 5) x) #b1) 1 0)
     (ite (= ((_ extract 6 6) x) #b1) 1 0)
     (ite (= ((_ extract 7 7) x) #b1) 1 0)
     (ite (= ((_ extract 8 8) x) #b1) 1 0)))
(define-fun probed-mask ((x (_ BitVec 9))) Bool
  (or (= x (_ bv0 9)) (= x (_ bv1 9)) (= x (_ bv2 9)) (= x (_ bv4 9))
      (= x (_ bv8 9)) (= x (_ bv16 9)) (= x (_ bv32 9)) (= x (_ bv64 9))
      (= x (_ bv128 9)) (= x (_ bv256 9))))
(declare-const mask (_ BitVec 9))
(push)
(assert (not (= (probed-mask mask) (<= (bit-count-9 mask) 1))))
(check-sat)
(pop)

; key = chunk * 512 + value. Applying a nine-bit probe changes just value.
(declare-const chunk (_ BitVec 3))
(declare-const value (_ BitVec 9))
(push)
(assert (not (= (bvxor (concat chunk value) ((_ zero_extend 3) mask))
                (concat chunk (bvxor value mask)))))
(check-sat)
(pop)

; Let a..g be the popcounts of the disjoint chunks, and h the last bit.
; Each set bit contributes to exactly one term in the full Hamming distance.
; A missed probe in the first six chunks costs >=2; the exact last costs >=1.
(declare-const a Int)
(declare-const b Int)
(declare-const c Int)
(declare-const d Int)
(declare-const e Int)
(declare-const f Int)
(declare-const g Int)
(declare-const h Int)
(assert (<= (+ a b c d e f g h) 12))
(assert (and (>= a 2) (>= b 2) (>= c 2) (>= d 2) (>= e 2) (>= f 2)
             (>= g 1) (>= h 0)))
(check-sat)
