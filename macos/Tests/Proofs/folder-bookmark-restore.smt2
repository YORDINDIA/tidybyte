; Run z3 folder-bookmark-restore.smt2. Expected: unsat, unsat, sat.
; AppViewModel+StoreSelection.swift, resolveSavedBookmarksAsync: after paths
; pair by count, each slot contributes its resolved URL or its saved path.
; Opaque folder identities represent standardized file URLs under Swift equality.
; The evolving sequence is the ordered list retained from earlier slots.
; Foundation bookmark creation, sandbox grants, and URL equality are inputs.
(declare-sort Folder 0)
(define-sort Folders () (Seq Folder))
(declare-const prior Folders)
(declare-const resolved Folder)
(declare-const saved Folder)
(declare-const usable Bool)
(define-fun slot () Folder (ite usable resolved saved))
(define-fun known ((xs Folders) (f Folder)) Bool (seq.contains xs (seq.unit f)))
(define-fun extended () Folders
  (ite (known prior slot) prior (seq.++ prior (seq.unit slot))))
(declare-const f Folder)

; Induction step from an arbitrary processed prefix, starting with empty.
; First occurrences append exactly once, and earlier slots retain their order.
(push)
(assert (not (and
  (seq.prefixof prior extended)
  (= (known extended f) (or (known prior f) (= slot f)))
  (= (seq.len extended) (+ (seq.len prior) (ite (known prior slot) 0 1))))))
(check-sat)
(pop)

; In the queued MainActor task there is no suspension between the snapshot
; check and the final write. completed stands for the normalized result above.
; A count mismatch still allows tracking usable scopes in the unchanged
; selection; this obligation concerns only writes to the selection.
(declare-const snapshot Folders)
(declare-const live Folders)
(declare-const completed Folders)
(declare-const nPaths Int)
(declare-const nBookmarks Int)
(define-fun paired () Bool (= nPaths nBookmarks))
(define-fun wouldWrite () Bool (and paired (> (seq.len completed) 0) (distinct live completed)))
(define-fun after () Folders (ite (and (= live snapshot) wouldWrite) completed live))
(push)
(assert (or (distinct snapshot live) (not paired)))
(assert (distinct after live))
(check-sat)
(pop)

; Pre-fix: ignoring the snapshot has a concrete one-folder counterexample.
(push)
(assert (and (= nPaths 1) (= nBookmarks 1) (distinct saved resolved)
  (= snapshot (seq.unit saved)) (= completed snapshot) (= live (seq.unit resolved))))
(assert (distinct (ite wouldWrite completed live) live))
(check-sat)
(pop)
