; z3 ios/scripts/perf/resource-clear.smt2
; Expected: unsat (base), unsat (induction), unsat (clear postcondition),
; sat (old unlink loses a successful retry), sat (crash before disk cleanup).
;
; ResourceCache.removeAll, saveIfDirty and saveOnce in PhotoLibraryService.swift.
; One cache instance owns the destination and no other process or OS purge
; changes it. Rename is atomic on the same filesystem. Unlink of an existing
; destination succeeds; absence counts as already removed. A failed unlink of
; an existing file can leave it on disk and is outside the postcondition.
; A failed stage/rename and an exhausted retry budget leave the file unchanged.
; File operations serialize under fileLock; the successful rename also holds
; the memory lock through its tick comparison. A clear has TWO steps: advance
; tick and drop memory immediately, then later take fileLock to handle the file.
; Intervening clears/publications are allowed. Excludes integer overflow.
; resource-file.smt2 separately proves old stamped reads and snapshots cannot
; cross invalidation. Thus an accepted nonempty publication's capture tick
; identifies its generation. Ordinary additions can still await a later save.

(set-logic QF_LIA)
(define-fun none () Int (- 1)) ; optional nonemptyFileTick == nil
(declare-const t Int)           ; memory tick
(declare-const k Int)           ; actual destination: 0 absent, 1 empty, 2 nonempty
(declare-const born Int)        ; ghost: capture tick of actual contents (-1 if inherited)
(declare-const tag Int)         ; implementation's optional nonemptyFileTick
(define-fun inv ((tick Int) (kind Int) (origin Int) (marker Int)) Bool
  (and (<= 0 tick) (<= 0 kind 2) (<= none origin tick)
       (=> (= kind 0) (= origin none))
       (= marker (ite (= kind 2) origin none))))
(push)
(assert (<= 0 k 2)) ; any file inherited from a previous launch is untagged
(assert (not (inv 0 k none none)))
(check-sat)
(pop)

; op 0: clear memory or another tick-advancing eviction. 1: try publishing.
; 2: finish a delayed clear. 3: other work. The release order of delayed
; clears is arbitrary; allow even any positive past tick as its reset stamp.
(declare-const op Int)
(declare-const clear Int)
(declare-const captured Int)
(declare-const successful-io Bool)
(declare-const nonempty Bool)
(assert (and (inv t k born tag) (<= 0 op 3) (<= 0 captured t)))
(assert (=> (= op 2) (and (<= 1 clear t) successful-io)))
(define-fun publish () Bool (and (= op 1) successful-io (= captured t)))
(define-fun unlink () Bool (and (= op 2) successful-io (< tag clear)))
(define-fun nt () Int (ite (= op 0) (+ t 1) t))
(define-fun nk () Int (ite publish (ite nonempty 2 1) (ite unlink 0 k)))
(define-fun nb () Int (ite publish captured (ite unlink none born)))
(define-fun nm () Int (ite publish (ite nonempty captured none) (ite unlink none tag)))
(push)
(assert (not (inv nt nk nb nm)))
(check-sat)
(pop)

; The specification is stated using the actual disk contents' provenance,
; independently of the optional implementation marker tested by unlink.
(push)
(assert (and (= op 2) successful-io))
(assert (not (ite (and (= k 2) (>= born clear))
                  (and (= nk k) (= nb born))
                  (= nk 0))))
(check-sat)
(pop)

; Concrete counterexample at c9b615d. Memory clears at tick 1 while a saver
; holds fileLock. It restages at 1 after a fresh read, renames, and unlocks.
; The delayed clear historically unlinked whatever file was then present.
(push)
(assert (and (= t 1) (= k 2) (= born none) (= op 1) (= captured 1)
             successful-io nonempty (= clear 1)))
(define-fun old-disk-after-clear () Int 0)
(assert (and (= nk 2) (>= nm clear) (distinct nk old-disk-after-clear)))
(check-sat)
(get-value (clear captured nk nm old-disk-after-clear))
(pop)

; Process death after memory invalidation but before unlink can leave inherited
; data on disk. We prove normal completed I/O, not crash-durable permission reset.
(push)
(assert (and (= op 0) (= t 0) (= k 2) (= born none) (= nt 1) (= nk 2)))
(check-sat)
(pop)
