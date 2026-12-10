; A deletion review can remove only the current deck's outstanding marks.
; One row (folder-independent asset identity, deck, persisted decision) is
; arbitrary. SwiftData's successful fetch is assumed to return precisely the
; matching deck and IDs. The synchronous MainActor removal has no suspension.
; Expected: unsat, unsat, unsat, sat.
(declare-sort Asset 0)
(declare-sort Deck 0)
(declare-datatypes () ((Decision absent marked keep skip album convert keepLive)))
(declare-const id Asset)
(declare-const deck Deck)
(declare-const reviewing Deck)
(declare-const requested (Array Asset Bool))
(declare-const pending (Array Asset Bool))
(declare-const prior Decision)
(define-fun matched () Bool
  (and (= deck reviewing) (select requested id) (select pending id)))
(define-fun revised () Decision
  (ite (and matched (= prior marked)) absent prior))

; A later decision that superseded a pending mark survives the review.
(push)
(assert (distinct prior marked))
(assert (distinct revised prior))
(check-sat)
(pop)

; A mark on a different deck, an unrelated asset or an ineligible ID survives.
(push)
(assert (not matched))
(assert (distinct revised prior))
(check-sat)
(pop)

; A requested, pending mark in its original deck is removed.
(push)
(assert (and matched (= prior marked) (distinct revised absent)))
(check-sat)
(pop)

; The earlier removal filtered only by deck and requested ID. Saving a new
; keep in the same deck while an older session retained the mark lost the keep.
(push)
(define-fun earlier () Decision
  (ite (and (= deck reviewing) (select requested id)) absent prior))
(assert (and matched (= prior keep) (distinct earlier prior)))
(check-sat)
(pop)
