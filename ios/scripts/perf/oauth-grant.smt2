; z3 ios/scripts/perf/oauth-grant.smt2
; Expected: six unsat obligations; four sat witnesses (old same-value and
; ABA refreshes, concurrent sign-ins, refused Keychain deletion).
;
; GoogleAuthService.accessToken/signOut/store/clearTokens. One @MainActor
; service instance and one Keychain item. Each step is the synchronous segment
; after an await; an arbitrary number of other operations may finish first.
; Capture reads the grant and credential counters together before suspension.
; A positive integer represents an entire Tokens value (including expiry);
; two replies may install exactly the same value. Zero represents nil. No
; uniqueness, increasing expiry, monotonic wall clock or remote revocation
; timing is assumed. A returning integer increment fits the iOS Swift Int.
;
; Keychain calls are synchronous, without external writers/reentrant callbacks;
; a failed add/update preserves the previous item. Disk parity additionally
; requires successful deletions. Storage-before-publication and the source
; guards below are the transition rules. Transport/decoding failures, other
; HTTP errors and fast-path reads do not mutate local credentials. API replies
; are otherwise arbitrary. Returned access tokens may later expire or be
; rejected remotely. A fresh sign-in linearizes at its successful store.
(set-logic ALL)
(declare-datatypes () ((State (state (grant Int) (revision Int) (memory Int) (disk Int)))))
(declare-datatypes () ((Action idle sign-in empty-sign-out refresh-ok refresh-invalid revoke-ok)))
(define-fun refresh ((a Action)) Bool (or (= a refresh-ok) (= a refresh-invalid)))
; accessToken: a changed generation throws; a changed revision with a current
; token returns the sibling's access token. Only the remaining branch can write.
(define-fun reuse ((s State) (g Int) (r Int)) Bool
  (and (= g (grant s)) (distinct (memory s) 0) (distinct r (revision s))))
(define-fun owns ((s State) (g Int) (r Int)) Bool
  (and (= g (grant s)) (not (reuse s g r))))
(define-fun writes ((s State) (a Action) (g Int) (r Int) (ok Bool)) Bool
  (and ok (or (= a sign-in) (and (= a refresh-ok) (owns s g r)))))
; revoke-ok means the revoke returned 200 or 400. Its owner is the GRANT.
(define-fun clears ((s State) (a Action) (g Int) (r Int)) Bool
  (or (and (= a empty-sign-out) (= (memory s) 0))
      (and (= a refresh-invalid) (owns s g r))
      (and (= a revoke-ok) (= g (grant s)))))
(define-fun after ((s State) (a Action) (g Int) (r Int) (value Int)
                   (write-ok Bool) (delete-ok Bool)) State
  (let ((w (writes s a g r write-ok)) (c (clears s a g r)))
    (state
      (ite (or c (and w (= a sign-in))) (+ (grant s) 1) (grant s))
      (ite (and w (= a refresh-ok)) (+ (revision s) 1) (revision s))
      (ite c 0 (ite w value (memory s)))
      (ite (and c delete-ok) 0 (ite w value (disk s))))))

; Snapshot of one operation that actually started with a refreshable credential.
(declare-const g0 Int)
(declare-const r0 Int)
(declare-const original Int)
(assert (and (<= 0 g0 9223372036854775807) (<= 0 r0 9223372036854775807) (> original 0)))
(define-fun initial () State (state g0 r0 original original))
; Ghost counts are completed new grants/clears and successful refresh writes
; since the snapshot. While no grant ended, the captured nonnil credential
; can be replaced only by another nonnil credential.
(define-fun invariant ((s State) (boundaries Int) (refreshes Int)) Bool
  (and (>= boundaries 0) (>= refreshes 0) (= (grant s) (+ g0 boundaries))
       (= (revision s) (+ r0 refreshes)) (= (memory s) (disk s))
       (=> (= boundaries 0) (> (memory s) 0))
       (=> (and (= boundaries 0) (= refreshes 0)) (= (memory s) original))))
(push)
(assert (not (invariant initial 0 0)))
(check-sat)
(pop)

(declare-const s State)
(declare-const boundaries Int)
(declare-const refreshes Int)
(assert (invariant s boundaries refreshes))
(declare-const a Action)
(declare-const g Int) ; actual request's capture, not necessarily the tracked one
(declare-const r Int)
(declare-const value Int)
(declare-const ok Bool)
(assert (> value 0))
(define-fun next () State (after s a g r value ok true))
(assert (and (<= (grant next) 9223372036854775807) (<= (revision next) 9223372036854775807)))
(define-fun next-boundaries () Int
  (+ boundaries (ite (or (and (= a sign-in) ok) (clears s a g r)) 1 0)))
(define-fun next-refreshes () Int
  (+ refreshes (ite (and (= a refresh-ok) (owns s g r) ok) 1 0)))
(push)
(assert (not (invariant next next-boundaries next-refreshes)))
(check-sat)
(pop)

; A pending refresh (200 or 400/401) or accepted revoke cannot mutate a
; later grant, even if reauthorization supplied the same credential bytes.
(push)
(assert (and (> boundaries 0) (= g g0) (= r r0) (or (refresh a) (= a revoke-ok))))
(assert (or (distinct next s) (writes s a g r ok) (clears s a g r)))
(check-sat)
(pop)

; An arbitrarily late sibling of a successful refresh within the same grant
; reuses the current token on 200/400/401 and makes no local mutation.
(push)
(assert (and (= boundaries 0) (> refreshes 0) (= g g0) (= r r0) (refresh a)))
(assert (or (not (reuse s g r)) (distinct next s) (writes s a g r ok) (clears s a g r)))
(check-sat)
(pop)

; An accepted revoke of the still-current grant DOES clear the credential,
; including any credential supplied by a sibling refresh while it waited.
(push)
(assert (and (= boundaries 0) (= g g0) (= a revoke-ok)))
(assert (or (distinct (memory next) 0) (distinct (disk next) 0)
            (distinct (grant next) (+ g0 1)) (distinct (revision next) (revision s))))
(check-sat)
(pop)

; A failed store neither publishes a credential nor claims either counter.
(push)
(assert (and (or (= a sign-in) (= a refresh-ok)) (not ok) (distinct next s)))
(check-sat)
(pop)

; Reachable traces illustrating 11a9281's value comparison. That code let
; a sibling mutate when the grant matched and the captured Tokens value was
; still present. No credential uniqueness is guaranteed by the decoder.
(define-fun old-owns ((current State)) Bool
  (and (= (grant current) g0) (or (= (memory current) 0) (= (memory current) original))))
(define-fun same () State (after initial refresh-ok g0 r0 original true true))
(push)
(assert (and (= g0 0) (= r0 0) (= original 1) (old-owns same) (not (owns same g0 r0))))
(check-sat)
(get-value (initial same))
(pop)

; Successful writes original -> temporary -> original. The second request
; starts after the first commits; the original losing request has stayed paused.
(define-fun first () State (after initial refresh-ok g0 r0 2 true true))
(define-fun restored () State (after first refresh-ok (grant first) (revision first) original true true))
(push)
(assert (and (= g0 0) (= r0 0) (= original 1) (old-owns restored) (not (owns restored g0 r0))))
(check-sat)
(get-value (first restored))
(pop)

; Deliberately overlapping sign-ins both commit in completion order.
; No sign-in initiation-order guarantee is implemented by this service.
(define-fun new-login () State (after initial sign-in g0 r0 2 true true))
(define-fun late-login () State (after new-login sign-in g0 r0 3 true true))
(push)
(assert (and (= g0 0) (= r0 0) (= original 1) (= (memory late-login) 3)))
(check-sat)
(get-value (new-login late-login))
(pop)

; clearTokens ignores the delete status. A refused delete can leave an old
; Keychain record for a later process although the current service signed out.
(define-fun refused-delete () State (after initial revoke-ok g0 r0 original true false))
(push)
(assert (and (= g0 0) (= r0 0) (= original 1) (distinct (memory refused-delete) (disk refused-delete))))
(check-sat)
(get-value (refused-delete))
(pop)
