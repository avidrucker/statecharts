(ns com.fulcrologic.statecharts.late-binding-spec
  "Rule: W3C SCXML 5.3.3. With late binding, a state's <data> MUST be given its value when the
     state is first entered, and only then.
   IRP test 280 covers the first entry; no W3C test covers a later entry. This chart enters b
   twice, changing v between the two entries, and runs on all four engines of the IRP runner
   (sync; async with plain values, resolved promises and deferred promises).
   Catches: late-bound <data> given its value again on each entry, or never."
  (:require
    [com.fulcrologic.statecharts.chart :as chart]
    [com.fulcrologic.statecharts.elements :refer [state final transition on-entry assign data-model]]
    [com.fulcrologic.statecharts.irp.runner :as runner]
    [fulcro-spec.core :refer [=>]]))

(def late-reentry
  (chart/statechart {:initial :_root :binding :late}
    (state {:id :_root :initial :a}
      (data-model {:expr {:visits 0}})
      (state {:id :a}
        ;; Before b is entered, its v has no value.
        (transition {:event :go :cond (fn [_ d] (nil? (:v d))) :target :b})
        (transition {:event :go :target :fail}))
      (state {:id :b}
        (data-model {:expr {:v 1}})
        (on-entry {}
          (assign {:location [:visits] :expr (fn [_ d] (inc (:visits d)))}))
        ;; First entry: v was given its value 1.
        (transition {:cond (fn [_ d] (and (= 1 (:visits d)) (= 1 (:v d)))) :target :elsewhere})
        ;; Second entry: v keeps the 5 it was set to while b was inactive.
        (transition {:cond (fn [_ d] (and (= 2 (:visits d)) (= 5 (:v d)))) :target :pass})
        (transition {:target :fail}))
      (state {:id :elsewhere}
        (on-entry {}
          (assign {:location [:v] :expr (fn [_ _] 5)}))
        (transition {:target :b}))
      (final {:id :pass})
      (final {:id :fail}))))

(runner/async-specification "late binding: <data> is given its value on the first entry only"
  "reaches pass"
  (runner/passes? late-reentry [:go]) => true)
