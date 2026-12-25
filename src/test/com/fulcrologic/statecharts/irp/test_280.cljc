(ns com.fulcrologic.statecharts.irp.test-280
  "IRP test 280 — late binding: with `:binding :late`, the `<data>` of state s1 is not given
   its value until s1 is entered, so Var2 has no value in s0. It is given its value before
   s1's on-entry runs, so s1's on-entry can copy it into Var1.

   `typeof Var2 === 'undefined'` becomes `(nil? (:Var2 d))`: in the flat data model, a
   variable that has no value yet is absent.

   Source: https://www.w3.org/Voice/2013/scxml-irp/280/test280.txml"
  (:require
    [com.fulcrologic.statecharts.chart :as chart]
    [com.fulcrologic.statecharts.elements :refer [state final transition on-entry assign data-model]]
    [com.fulcrologic.statecharts.irp.runner :as runner]
    [fulcro-spec.core :refer [=>]]))

(def chart-280
  (chart/statechart {:initial :_root :binding :late}
    (data-model {:expr {:Var1 nil}})
    (state {:id :_root :initial :s0}
      (state {:id :s0}
        (transition {:cond (fn [_ d] (nil? (:Var2 d))) :target :s1})
        (transition {:target :fail}))
      (state {:id :s1}
        (data-model {:expr {:Var2 1}})
        (on-entry {}
          (assign {:location [:Var1] :expr (fn [_ d] (:Var2 d))}))
        (transition {:cond (fn [_ d] (and (some? (:Var1 d)) (= (:Var1 d) (:Var2 d)))) :target :pass})
        (transition {:target :fail}))
      (final {:id :pass})
      (final {:id :fail}))))

(runner/async-specification "IRP test 280 — late binding gives s1's data its value on entry, not before"
  "reaches pass"
  (runner/passes? chart-280 []) => true)
