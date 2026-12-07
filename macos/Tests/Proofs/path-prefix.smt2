; Run "z3 path-prefix.smt2". All four queries must be unsat.
; SQLite BINARY compares byte strings in lexicographic order. For UTF-8 these definitions
; cover the path query (separator 0x2f) and the v7 fingerprint backfill
; (folder = legacy ID + ":", separator 0x3a).
(declare-datatype Bytes ((empty) (cons (head (_ BitVec 8)) (tail Bytes))))
(define-fun-rec cat ((x Bytes) (y Bytes)) Bytes
  (ite ((_ is empty) x) y (cons (head x) (cat (tail x) y))))
(define-fun-rec lt ((x Bytes) (y Bytes)) Bool
  (ite ((_ is empty) x) (not ((_ is empty) y))
    (and (not ((_ is empty) y))
         (or (bvult (head x) (head y))
             (and (= (head x) (head y)) (lt (tail x) (tail y)))))))
(define-fun-rec starts ((x Bytes) (prefix Bytes)) Bool
  (or ((_ is empty) prefix)
      (and (not ((_ is empty) x)) (= (head x) (head prefix))
           (starts (tail x) (tail prefix)))))
(declare-const separator (_ BitVec 8))
(assert (bvult separator #xff))
(define-fun correct ((folder Bytes) (path Bytes)) Bool
  (let ((low (cat folder (cons separator empty)))
        (high (cat folder (cons (bvadd separator #x01) empty))))
    (= (starts path low) (and (not (lt path low)) (lt path high)))))
(declare-const folder Bytes)
(declare-const path Bytes)
(declare-const a (_ BitVec 8))
(declare-const b (_ BitVec 8))
; Base case, folder = empty. Split the path into its two constructors.
(push)
(assert (not (correct empty empty)))
(check-sat)
(pop)
(push)
(assert (not (correct empty (cons b path))))
(check-sat)
(pop)
; Induction step, folder = cons(a, folder). If the path is non-empty,
; use the induction hypothesis at its tail.
(push)
(assert (not (correct (cons a folder) empty)))
(check-sat)
(pop)
(push)
(assert (correct folder path))
(assert (not (correct (cons a folder) (cons b path))))
(check-sat)
(pop)
