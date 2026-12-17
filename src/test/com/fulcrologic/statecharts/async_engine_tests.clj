(ns com.fulcrologic.statecharts.async-engine-tests
  "Runs the whole test suite with the async processor in place of the sync one. The async processor promises to behave
   identically when expressions return plain values, and this checks it with every spec written for the sync one.

   Run: clojure -J-Dguardrails.enabled=true -J-Dguardrails.config=guardrails-test.edn -M:dev:test:async-engine-tests"
  (:require
    [com.fulcrologic.statecharts.algorithms.v20150901 :as sync]
    [com.fulcrologic.statecharts.algorithms.v20150901-async :as async]
    [kaocha.runner :as kaocha]))

(defn -main [& args]
  (alter-var-root #'sync/new-processor (constantly async/new-processor))
  ;; Without this, a swap that stopped working would go unnoticed, because the specs pass either way.
  (when (= (class (sync/new-processor)) com.fulcrologic.statecharts.algorithms.v20150901.Processor)
    (throw (ex-info "The sync processor is still in use" {})))
  (apply kaocha/-main args))
