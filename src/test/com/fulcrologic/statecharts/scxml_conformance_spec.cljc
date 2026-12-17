(ns com.fulcrologic.statecharts.scxml-conformance-spec
  "Behavior that the W3C IRP tests do not cover, or that is covered only by IRP tests we skip. Charts run through the
   IRP runner, so each is checked (in strict mode) under the sync processor, the async processor, and
   promise-returning expressions."
  (:require
    [com.fulcrologic.statecharts :as sc]
    [com.fulcrologic.statecharts.chart :as chart]
    [com.fulcrologic.statecharts.data-model.operations :as ops]
    [com.fulcrologic.statecharts.data-model.working-memory-data-model :as wmdm]
    [com.fulcrologic.statecharts.elements :refer [assign data-model done-data final finalize foreach history initial
                                                  invoke on-entry on-exit parallel raise script Send state transition]]
    [com.fulcrologic.statecharts.environment :as env]
    [com.fulcrologic.statecharts.irp.runner :as runner]
    [com.fulcrologic.statecharts.protocols :as sp]
    [com.fulcrologic.statecharts.simple :as simple]
    #?(:cljs [promesa.core :as p])
    [fulcro-spec.core :refer [=> assertions specification]]))

(defn- boom [] (script {:expr (fn [_ _] (throw (ex-info "boom" {})))}))

(defn- event-data [f] (fn [_ {:keys [_event]}] (f (:data _event))))

(defn- nested-chart
  "A chart with `children` in a state :_root. The runner only sees `:pass` and `:fail` if they are not top-level states,
   because reaching a top-level final state ends the session."
  [& children]
  (chart/statechart {} (apply state {:id :_root} children)))

(defn- chart-with-child
  "A `nested-chart` of `children`, run with `child` registered as `::child`."
  [child & children]
  (runner/with-helper-charts (apply nested-chart children) {::child child}))

(defn- aborted-block-states
  "States that go to `:pass` iff the next internal events are ONE `error-event` and nothing else. The block under test
   ends with `(raise {:event :after})`, which must not run."
  [error-event]
  [(state {:id :saw-error}
     (on-entry {} (raise {:event :end}))
     (transition {:event [:after error-event] :target :fail})
     (transition {:event :end :target :pass}))
   (final {:id :pass})
   (final {:id :fail})])

;; -----------------------------------------------------------------------------
;; Invocations
;; -----------------------------------------------------------------------------

(def greeting-child
  (chart/statechart {}
    (state {:id :c}
      (on-entry {} (Send {:event :hello :target :_parent :content (fn [_ _] {:v 7})})))))

(def finalize-chart
  (chart-with-child greeting-child
    (state {:id :s0}
      (invoke {:id :kid :type :statechart :src ::child}
        (finalize {}
          (assign {:location [:got] :expr (event-data :v)})))
      (transition {:event :hello :cond (fn [_ {:keys [got]}] (= 7 got)) :target :pass})
      (transition {:event :hello :target :fail}))
    (final {:id :pass})
    (final {:id :fail})))

(def event-after-finalize-chart
  (chart-with-child greeting-child
    (state {:id :s0}
      (invoke {:id :kid :type :statechart :src ::child}
        (finalize {} (script {:expr (fn [_ _] nil)})))
      (transition {:event :hello :target :s1}
        (assign {:location [:seen] :expr (event-data :v)})))
    (state {:id :s1}
      (transition {:cond (fn [_ {:keys [seen]}] (= 7 seen)) :target :pass}))
    (final {:id :pass})))

(runner/async-specification "finalize (W3C §6.5)"
  "runs before transitions are selected, so their conditions see the data it stored"
  (runner/passes? finalize-chart) => true
  "leaves _event in place for the content of the transition"
  (runner/passes? event-after-finalize-chart) => true)

(def farewell-child
  (chart/statechart {}
    (state {:id :c}
      (on-exit {} (Send {:event :child-stopped :target :_parent})))))

(defn- stop-chart
  "Goes to `:pass` iff the child of `invoke-attrs` stops when its state exits, after `:changed` was set to true."
  [invoke-attrs]
  (chart-with-child farewell-child
    (state {:id :s0}
      (invoke (merge {:id :kid} invoke-attrs))
      (transition {:event :change} (assign {:location [:changed] :expr (fn [_ _] true)}))
      (transition {:event :leave :target :s1}))
    (state {:id :s1}
      (transition {:event :child-stopped :target :pass}))
    (final {:id :pass})))

(runner/async-specification "An active invocation is stopped when its state exits"
  "even if its typeexpr would now give another type"
  (runner/passes? (stop-chart {:src      ::child
                               :typeexpr (fn [_ {:keys [changed]}] (if changed :other :statechart))})
    [:change :leave]) => true
  "even if its srcexpr would now throw"
  (runner/passes? (stop-chart {:type    :statechart
                               :srcexpr (fn [_ {:keys [changed]}]
                                          (if changed (throw (ex-info "srcexpr evaluated again" {})) ::child))})
    [:change :leave]) => true)

(def finished-child
  (chart/statechart {}
    (state {:id :c}
      (on-entry {}
        (Send {:event :ghost :target :_parent :delay 20})
        (Send {:event :now :target :_parent}))
      (transition {:target :done}))
    (final {:id :done})))

(def finished-child-chart
  (chart-with-child finished-child
    (state {:id :r}
      (transition {:event :ghost :target :fail})
      (state {:id :s0}
        (invoke {:id :kid :type :statechart :src ::child})
        (transition {:event :now :target :s1}))
      (state {:id :s1}
        (on-entry {} (Send {:event :timeout :delay 80}))
        (transition {:event :timeout :target :pass})))
    (final {:id :pass})
    (final {:id :fail})))

(def cancelled-child
  (chart/statechart {}
    (state {:id :c}
      (on-entry {} (Send {:event :ghost :target :_parent :delay 20})))))

(def cancelled-child-chart
  (chart-with-child cancelled-child
    (state {:id :r}
      (transition {:event :ghost :target :fail})
      (state {:id :s0}
        (on-entry {} (Send {:event :leave}))
        (invoke {:id :kid :type :statechart :src ::child})
        (transition {:event :leave :target :s1}))
      (state {:id :s1}
        (on-entry {} (Send {:event :timeout :delay 80}))
        (transition {:event :timeout :target :pass})))
    (final {:id :pass})
    (final {:id :fail})))

(runner/async-specification "Delayed sends end with the session that sent them (W3C §6.2.3)"
  "when an invoked chart finishes. What it sent without a delay still arrives."
  (runner/passes-with-delays? finished-child-chart) => true
  "when an invoked chart is cancelled"
  (runner/passes-with-delays? cancelled-child-chart) => true)

(def skipped-invocation-chart
  (chart-with-child greeting-child
    (state {:id :r}
      (transition {:event :hello :target :fail})
      (state {:id :s0}
        (invoke {:id :kid :type :statechart :src ::child})
        (transition {:target :s1}))
      (state {:id :s1}
        (on-entry {} (Send {:event :timeout :delay 30}))
        (transition {:event :timeout :target :pass})))
    (final {:id :pass})
    (final {:id :fail})))

(def done-data-chart
  (chart-with-child (chart/statechart {} (final {:id :done} (done-data {:expr (fn [_ _] {:x 1})})))
    (state {:id :s0}
      (invoke {:id :kid :type :statechart :src ::child})
      (transition {:event :done.invoke.kid :cond (event-data #(= {:x 1} %)) :target :pass}))
    (final {:id :pass})))

(runner/async-specification "Starting and finishing an invocation"
  "an invocation does not start when its state is left within the same macrostep"
  (runner/passes-with-delays? skipped-invocation-chart) => true
  "done.invoke carries the done data of the child"
  (runner/passes? done-data-chart) => true)

(specification "Two sessions that invoke a chart with the same explicit invoke id"
  (let [{::sc/keys [processor working-memory-store event-queue] :as env} (simple/simple-env)
        wmem  (fn [sid] (sp/get-working-memory working-memory-store env sid))
        save! (fn [sid w] (sp/save-working-memory! working-memory-store env sid w))
        step! (fn [sid event] (save! sid (sp/process-event! processor env (wmem sid) event)))
        sent  (fn [sid] (mapv :name (get @(:session-queues event-queue) sid)))]
    (simple/register! env ::child (chart/statechart {} (state {:id :c})))
    (simple/register! env ::main
      (chart/statechart {}
        (state {:id :a}
          (invoke {:id :kid :type :statechart :src ::child})
          (transition {:event :leave :target :b}))
        (state {:id :b})))
    (doseq [sid [:s1 :s2]]
      (save! sid (sp/start! processor env ::main {::sc/session-id sid})))
    (assertions
      "the second does not replace the running child of the first"
      (::sc/parent-session-id (wmem :kid)) => :s1
      "the second is told that its invocation failed"
      (sent :s1) => []
      (sent :s2) => [:error.platform])
    (step! :s2 :leave)
    (assertions
      "the second does not stop the child of the first"
      (some? (wmem :kid)) => true)
    (step! :s1 :leave)
    (assertions
      "the first still stops its own child"
      (wmem :kid) => nil)
    (save! :s3 (sp/start! processor env ::main {::sc/session-id :s3}))
    (assertions
      "the id can be used again once the child is gone"
      (::sc/parent-session-id (wmem :kid)) => :s3)
    (sp/delete-working-memory! working-memory-store env :s3)
    (save! :s4 (sp/start! processor env ::main {::sc/session-id :s4}))
    (assertions
      "a child whose own parent session no longer exists is replaced"
      (::sc/parent-session-id (wmem :kid)) => :s4)))

;; -----------------------------------------------------------------------------
;; Errors in executable content
;; -----------------------------------------------------------------------------

(defn- foreach-chart [& body]
  (apply nested-chart
    (state {:id :s0}
      (on-entry {}
        (foreach {:array (fn [_ _] [1 2]) :item [:i]} body)
        (raise {:event :after}))
      (transition {:event :error.execution :target :saw-error}))
    (aborted-block-states :error.execution)))

(def history-error-chart
  (apply nested-chart
    (state {:id :r}
      (transition {:event :error.execution :target :saw-error})
      (state {:id :s0}
        (transition {:target :h}))
      (state {:id :s1}
        (history {:id :h}
          (transition {:target :s2}
            (boom)
            (raise {:event :after})))
        (state {:id :s2})))
    (aborted-block-states :error.execution)))

(def orphan-chart
  (apply nested-chart
    (state {:id :s0}
      (on-entry {}
        (Send {:event :hi :target :_parent})
        (raise {:event :after}))
      (transition {:event :hi :target :fail})
      (transition {:event :error.communication :target :saw-error}))
    (aborted-block-states :error.communication)))

(runner/async-specification "In strict mode, an error queues one event and skips the rest of the block"
  "from content of a foreach (W3C §4.6.3)"
  (runner/passes? (foreach-chart (boom))) => true
  "from content of a nested foreach"
  (runner/passes? (foreach-chart (foreach {:array (fn [_ _] [1 2]) :item [:j]} (boom)))) => true
  "from the default content of a history node"
  (runner/passes? history-error-chart) => true
  "from a send to :_parent in a session that has none. The event does not come back to the sender. (W3C §C.1)"
  (runner/passes? orphan-chart) => true)

;; -----------------------------------------------------------------------------
;; Data
;; -----------------------------------------------------------------------------

(def data-order-chart
  (nested-chart
    (state {:id :r}
      (transition {:cond (fn [_ {:keys [order]}] (= (vec (range 40)) order)) :target :pass})
      (transition {:target :fail})
      (mapv (fn [i]
              (state {:id (keyword (str "s" i))}
                (data-model {:expr (fn [_ {:keys [order]}]
                                     [(ops/assign :order (conj (or order []) i))])})))
        (range 40)))
    (final {:id :pass})
    (final {:id :fail})))

(def delete-chart
  (nested-chart
    (data-model {:expr {:x 1 :y 2 :z 3}})
    (state {:id :s0}
      (on-entry {} (script {:expr (fn [env _] (env/delete! env :x [:ROOT :y]) nil)}))
      (transition {:cond   (fn [_ data] (= {:z 3} (select-keys data [:x :y :z])))
                   :target :pass}))
    (final {:id :pass})))

(def false-data-chart
  (nested-chart
    (state {:id :s0}
      (on-entry {}
        (raise {:event :raised :data false})
        (Send {:event :sent :content (fn [_ _] false)}))
      (transition {:event :raised :cond (event-data false?) :target :s1}))
    (state {:id :s1}
      (transition {:event :sent :cond (event-data false?) :target :pass}))
    (final {:id :pass})))

(runner/async-specification "Data"
  "early data models are initialized in document order"
  (runner/passes? data-order-chart) => true
  "env/delete! removes keys and paths"
  (runner/passes? delete-chart) => true
  "raise and send deliver false as the event data"
  (runner/passes? false-data-chart) => true)

;; -----------------------------------------------------------------------------
;; Entry, exit and selection
;; -----------------------------------------------------------------------------

(def initial-content-chart
  (chart/statechart {}
    (initial {}
      (transition {:target :s1}
        (assign {:location [:n] :expr (fn [_ {:keys [n]}] (inc (or n 0)))})))
    (state {:id :s0})
    (state {:id :s1}
      (state {:id :s2}
        (on-entry {} (assign {:location [:n-at-entry] :expr (fn [_ {:keys [n]}] n)}))
        (transition {:cond (fn [_ {:keys [n n-at-entry]}] (= 1 n n-at-entry)) :target :pass}))
      (final {:id :pass}))))

(def history-content-chart
  (nested-chart
    (state {:id :s0}
      (transition {:target :h}))
    (state {:id :s1}
      (history {:id :h}
        (transition {:target :s2} (raise {:event :default-content})))
      (state {:id :s2})
      (transition {:event :default-content :target :pass}))
    (final {:id :pass})))

(def conflict-chart
  (nested-chart
    (parallel {:id :p}
      (transition {:event :e :target :fail})
      (state {:id :a})
      (state {:id :b}
        (transition {:event :e :target :pass})))
    (final {:id :pass})
    (final {:id :fail})))

(def parallel-done-chart
  (nested-chart
    (state {:id :r}
      (transition {:event :done.state.p :cond (fn [_ {:keys [b-done]}] b-done) :target :pass})
      (transition {:event :done.state.p :target :fail})
      (parallel {:id :p}
        (state {:id :a}
          (state {:id :a1} (transition {:event :e1 :target :af}))
          (final {:id :af}))
        (state {:id :b}
          (state {:id :b1}
            (transition {:event :e2 :target :bf}
              (assign {:location [:b-done] :expr (fn [_ _] true)})))
          (final {:id :bf}))))
    (final {:id :pass})
    (final {:id :fail})))

(runner/async-specification "Entering states and selecting transitions"
  "content of the chart's own initial transition runs once, before the target is entered"
  (runner/passes? initial-content-chart) => true
  "default content of a history node runs when there is no history"
  (runner/passes? history-content-chart) => true
  "a transition beats a conflicting one of its ancestor, even if that was selected first"
  (runner/passes? conflict-chart [:e]) => true
  "a parallel state is done only when all of its regions are"
  (runner/passes? parallel-done-chart [:e1 :e2]) => true)

(def looping-chart
  "Raises an event to itself until the processor stops it (or, so that a missing limit fails instead of hanging, until
   3000)."
  (chart/statechart {}
    (data-model {:expr {:n 0}})
    (state {:id :s0}
      (on-entry {} (raise {:event :tick}))
      (transition {:event :tick :cond (fn [_ {:keys [n]}] (< n 3000))}
        (assign {:location [:n] :expr (fn [_ {:keys [n]}] (inc n))})
        (raise {:event :tick})))))

(defn- counting-state
  "A state that takes `n` microsteps and then goes to `target`."
  [n target & children]
  (apply state {:id :counting}
    (transition {:cond   (fn [_ {:keys [i]}] (= n i))
                 :target target})
    (transition {:cond (fn [_ {:keys [i]}] (< (or i 0) n))}
      (assign {:location [:i] :expr (fn [_ {:keys [i]}] (inc (or i 0)))}))
    children))

(def two-long-macrosteps-chart
  "Takes 600 microsteps, and then starts a child that takes 600 of its own."
  (chart-with-child (chart/statechart {} (counting-state 600 :done) (final {:id :done}))
    (counting-state 600 :s1)
    (state {:id :s1}
      (invoke {:id :kid :type :statechart :src ::child})
      (transition {:event :done.invoke.kid :target :pass}))
    (final {:id :pass})))

(defn- after-run
  "Runs `chart` with `events` using `run`. Returns `(f wmem)` of the final working memory (a promise on CLJS)."
  [run chart events f]
  #?(:clj  (f (run chart events))
     :cljs (p/then (p/resolved (run chart events)) f)))

(defn- data-after [run chart events k]
  (after-run run chart events #(get (::wmdm/data-model %) k ::missing)))

(defn- reaches-pass? [run chart]
  (after-run run chart [] #(contains? (::runner/reached-finals %) :pass)))

(def plain-chart
  (chart/statechart {}
    (state {:id :s0} (transition {:event :e :target :s1}))
    (state {:id :s1})))

(runner/async-specification "Processing one external event"
  "stops an endless loop of internal events after 1000 microsteps"
  (data-after runner/run looping-chart [] :n) => 1000
  (data-after runner/run-async looping-chart [] :n) => 1000
  "counts the microsteps of each session separately"
  (reaches-pass? runner/run two-long-macrosteps-chart) => true
  (reaches-pass? runner/run-async two-long-macrosteps-chart) => true
  "leaves no _event behind"
  (data-after runner/run plain-chart [:e] :_event) => nil
  (data-after runner/run-async plain-chart [:e] :_event) => nil)

;; -----------------------------------------------------------------------------
;; Error events. The "control" assertions are the same setup without an error.
;; -----------------------------------------------------------------------------

(def ^:private throws (fn [& _] (throw (ex-info "boom" {}))))

(defn- kid [] (invoke {:id :kid :type :statechart :src ::child}))

(defn- with-results [& children] (apply nested-chart (concat children [(final {:id :pass}) (final {:id :fail})])))

(defn- done-state-chart [expr expected]
  (with-results
    (state {:id :r}
      (transition {:event :error.execution}
        (assign {:location [:err] :expr (fn [_ {:keys [err]}] (inc (or err 0)))}))
      (transition {:event :done.state.s1 :cond expected :target :pass})
      (transition {:event :done.state.s1 :target :fail})
      (state {:id :s0} (transition {:event :go :target :s1}))
      (state {:id :s1} (final {:id :f} (done-data {:expr expr}))))))

(defn- child-done-chart [expr expected]
  (chart-with-child (chart/statechart {} (final {:id :f} (done-data {:expr expr})))
    (state {:id :s0} (kid)
      (transition {:event :done.invoke.kid :cond expected :target :pass})
      (transition {:event :done.invoke.kid :target :fail}))
    (final {:id :pass})
    (final {:id :fail})))

(runner/async-specification "Control: done data without an error" "done data without an error arrives"
  (runner/passes? (done-state-chart (fn [_ _] {:x 1}) (fn [_ {:keys [_event err]}] (and (nil? err) (= {:x 1} (:data _event)))))
    [:go]) => true
  (runner/passes? (child-done-chart (fn [_ _] {:x 1}) (event-data #(= {:x 1} %)))) => true)

(runner/async-specification "An error in done data (W3C §5.7)" "an error in done data is reported once, and the state is done all the same"
  (runner/passes? (done-state-chart throws (fn [_ {:keys [_event err]}] (and (= 1 err) (empty? (:data _event))))) [:go]) => true)

(runner/async-specification "An error in the done data of a child" "a child whose done data fails still reports to its parent"
  (runner/passes? (child-done-chart throws (event-data empty?))) => true)

(defn- send-error-chart [content expected]
  (with-results (state {:id :s0} (on-entry {} content)
          (transition {:event :error.execution :cond (fn [_ {:keys [_event]}] (expected (:sendid _event))) :target :pass})
          (transition {:event :error.execution :target :fail}))))

(defn- failing-send [attrs] (Send (merge {:event :x :id :mine} attrs)))

(runner/async-specification "Control: errors and send ids" "a failed send queues an error; a failed script has no send id"
  (runner/passes? (send-error-chart (failing-send {:delayexpr throws}) (constantly true))) => true
  (runner/passes? (send-error-chart (boom) nil?)) => true)

(runner/async-specification "The error event of a failed send (W3C §5.10.1)" "the error names the send that failed, whichever part of it failed"
  (runner/passes? (send-error-chart (failing-send {:delayexpr throws}) #{:mine})) => true
  (runner/passes? (send-error-chart (failing-send {:content throws}) #{:mine})) => true
  (runner/passes? (send-error-chart (failing-send {:targetexpr throws}) #{:mine})) => true
  (runner/passes? (send-error-chart (Send {:event :x :idlocation [:loc] :content throws}) some?)) => true)
