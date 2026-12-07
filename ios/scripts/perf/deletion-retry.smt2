; PhotoLibraryService.retryDeletions after an ordinary failure of a bulk request. The initial
; fetch partitions unique requested IDs into present and initially absent.
; Each retry visits a distinct present ID. A true return is a confirmed write,
; false means the ID vanished, and an ordinary error means no write. The
; loop checks task cancellation before an attempt; a refusal stops the loop.
; The failed bulk attempt has no unreported writes. This models classifications
; delivered to the caller, not the timing of framework callbacks or storage I/O.
(declare-datatypes () ((Attempt wrote disappeared errored)
                       (Stop finished cancelled declined)
                       (Report success quiet refusal partial)))

; Pointwise induction for any requested or unrelated ID. "seen" and "failed"
; are ghost membership flags for attempts that settled and ordinary errors. A declined ID stays unsettled.
(declare-const present Bool)
(declare-const initially-absent Bool)
(declare-const current Bool)
(declare-const attempted Bool)
(declare-const deleted Bool)
(declare-const absent Bool)
(declare-const failed Bool)
(declare-const result Attempt)
(assert (not (and present initially-absent)))
(define-fun partition ((seen Bool) (d Bool) (a Bool) (f Bool)) Bool
  (and (=> seen present) (=> initially-absent a)
       (= (or d a f) (or seen initially-absent))
       (not (or (and d a) (and d f) (and a f)))))

(push)
(assert (not (partition false false initially-absent false)))
(check-sat)
(pop)

(assert (partition attempted deleted absent failed))
(assert (=> current (and present (not attempted))))
(define-fun next-deleted () Bool (or deleted (and current (= result wrote))))
(define-fun next-absent () Bool (or absent (and current (= result disappeared))))
(define-fun next-failed () Bool (or failed (and current (= result errored))))
(push)
; No outcome overlaps, previously settled IDs keep their disposition, and
; subtracting the two actual result sets selects exactly failed or still-unsettled IDs.
(assert (or (not (partition (or attempted current) next-deleted next-absent next-failed))
            (and (not current) (or (distinct next-deleted deleted) (distinct next-absent absent)
                                   (distinct next-failed failed)))
            (distinct (and present (not deleted) (not absent))
                      (or failed (and present (not attempted))))))
(check-sat)
(pop)

; Cardinality induction: each successful iteration moves its one fresh ID out
; of left and into exactly one bucket. "missing" counts only newly absent IDs:
; subtracting initially absent IDs from the initial present set has no effect.
(declare-const total Int) ; size of initial present set
(declare-const left Int)
(declare-const writes Int)
(declare-const missing Int)
(declare-const errors Int)
(assert (>= total 0))
(define-fun counts ((u Int) (d Int) (a Int) (f Int)) Bool
  (and (>= u 0) (>= d 0) (>= a 0) (>= f 0) (= total (+ u d a f))))

(define-fun represented ((d Bool) (a Bool) (f Bool) (dc Int) (ac Int) (fc Int)) Bool
  (and (=> d (> dc 0)) (=> (and present a) (> ac 0)) (=> f (> fc 0))))

(push)
(assert (not (and (counts total 0 0 0) (represented false initially-absent false 0 0 0))))
(check-sat)
(pop)

(assert (counts left writes missing errors))
(assert (represented deleted absent failed writes missing errors))
(define-fun next-writes () Int (+ writes (ite (= result wrote) 1 0)))
(define-fun next-missing () Int (+ missing (ite (= result disappeared) 1 0)))
(define-fun next-errors () Int (+ errors (ite (= result errored) 1 0)))
(push)
(assert (> left 0))
(assert (not (and (counts (- left 1) next-writes next-missing next-errors)
                  (represented next-deleted next-absent next-failed next-writes next-missing next-errors))))
(check-sat)
(pop)

(declare-const stop Stop)
(assert (= (= stop finished) (= left 0)))
(define-fun remaining () Int (- total writes missing))
(define-fun report () Report
  (ite (= stop finished) (ite (> errors 0) partial success)
       (ite (> writes 0) partial (ite (= stop cancelled) quiet refusal))))
(define-fun failed-count () Int
  (ite (= report partial) (ite (= stop finished) errors remaining) 0))

(push)
; At a partial return count all still-unsettled IDs (including the current ID
; on a refusal) and past ordinary failures. A finished pass has none unsettled.
; A plain cancellation
; reports zero writes and errors even if earlier reads found a vanished ID.
(assert (or (distinct remaining (+ errors left))
            (and (= report partial) (distinct failed-count (+ errors left)))
            (distinct (= report quiet) (and (= stop cancelled) (= writes 0)))
            (distinct (= report refusal) (and (= stop declined) (= writes 0)))
            (distinct (= report success) (and (= stop finished) (= errors 0)))))
(check-sat)
(pop)

; CleanupDeletion treats a CancellationError as quiet and applies no IDs.
; Both normal and partial results remove observed absences from the UI; only
; confirmed successful writes are credited, even when another ID is declined.
(define-fun credited () Bool (and (not (= report quiet)) deleted))
(define-fun removed-from-view () Bool (and (not (= report quiet)) (or deleted absent)))
(push)
(assert (or (distinct credited deleted)
            (distinct removed-from-view
                      (or deleted (and absent (not (and (= stop cancelled) (= writes 0))))))
            (and (not (or present initially-absent)) removed-from-view)))
(check-sat)
(pop)

; Before 3e1d147 a cancellation with empty succeededIds still threw a partial
; failure, prompting another delete when no write had occurred.
(define-fun old-report () Report (ite (= stop cancelled) partial report))
(push)
(assert (and (= total 1) (= left 1) (= stop cancelled)))
(assert (and (= old-report partial) (= report quiet) (= remaining 1) (= failed-count 0)))
(check-sat)
(get-value (total left writes old-report report remaining failed-count))
(pop)
