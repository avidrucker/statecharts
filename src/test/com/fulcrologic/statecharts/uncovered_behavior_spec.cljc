(ns com.fulcrologic.statecharts.uncovered-behavior-spec
  "Behavior that no other spec noticed when it was broken on purpose. Charts run through the IRP runner, so each is
   checked under the sync processor, the async processor, and promise-returning expressions."
  (:require
    [com.fulcrologic.statecharts :as sc]
    [com.fulcrologic.statecharts.algorithms.v20150901 :as alg]
    [com.fulcrologic.statecharts.algorithms.v20150901-async :as async]
    [com.fulcrologic.statecharts.chart :as chart]
    [com.fulcrologic.statecharts.data-model.operations :as ops]
    [com.fulcrologic.statecharts.data-model.working-memory-data-model :as wmdm]
    [com.fulcrologic.statecharts.elements :refer [final foreach invoke log on-entry
                                                  parallel raise script Send state transition]]
    [com.fulcrologic.statecharts.event-queue.manually-polled-queue :as mpq]
    [com.fulcrologic.statecharts.execution-model.lambda-async :as lambda-async]
    [com.fulcrologic.statecharts.invocation.multiplex :as mux]
    [com.fulcrologic.statecharts.invocation.multiplex-options :as mo]
    [com.fulcrologic.statecharts.invocation.multiplex-processor :as mp]
    [com.fulcrologic.statecharts.event-queue.event-processing :as ep]
    [com.fulcrologic.statecharts.irp.runner :as runner]
    [com.fulcrologic.statecharts.promise :as p]
    [com.fulcrologic.statecharts.protocols :as sp]
    [com.fulcrologic.statecharts.simple :as simple]
    [fulcro-spec.core :refer [=> assertions component specification]]))

(defn- passes-when
  "A chart that runs `children` in state :s0, and then passes iff `(ok? data)`."
  [ok? & children]
  (chart/statechart {}
    (state {:id :_root}
      (apply state {:id :s0}
        (concat children
          [(on-entry {} (raise {:event :check}))
           (transition {:event :check :cond (fn [_ data] (boolean (ok? data))) :target :pass})
           (transition {:event :check :target :fail})]))
      (final {:id :pass})
      (final {:id :fail}))))

;; -----------------------------------------------------------------------------
;; Invocations
;; -----------------------------------------------------------------------------

(def idlocation-chart
  "Passes iff the generated id that was stored is the one that the child's events carry."
  (runner/with-helper-charts
    (chart/statechart {}
      (state {:id :_root}
        (state {:id :s0}
          (invoke {:idlocation [:kid] :type :statechart :src ::talker})
          (transition {:event :hello
                       :cond  (fn [_ {:keys [kid _event]}] (and (some? kid) (= kid (:invokeid _event))))
                       :target :pass})
          (transition {:event :hello :target :fail}))
        (final {:id :pass})
        (final {:id :fail})))
    {::talker (chart/statechart {}
               (state {:id :c}
                 (on-entry {} (Send {:event :hello :target :_parent}))))}))

(runner/async-specification "idlocation of an invocation (W3C §6.4.1)"
  "gets the generated id"
  (runner/passes? idlocation-chart) => true)

;; -----------------------------------------------------------------------------
;; Values that look like data model operations
;; -----------------------------------------------------------------------------

(runner/async-specification "A vector of operations changes data only when a script returns it"
  "from a script"
  (runner/passes? (passes-when #(= 1 (:x %))
                    (on-entry {} (script {:expr (fn [_ _] [(ops/assign :x 1)])})))) => true
  "not from a condition, where it is just a true value"
  (runner/passes?
    (chart/statechart {}
      (state {:id :_root}
        (state {:id :s0} (transition {:cond (fn [_ _] [(ops/assign :x 1)]) :target :s1}))
        (state {:id :s1}
          (transition {:cond (fn [_ data] (contains? data :x)) :target :fail})
          (transition {:target :pass}))
        (final {:id :pass})
        (final {:id :fail})))) => true
  "not from an attribute of a send, or a log"
  (runner/passes? (passes-when #(not (contains? % :x))
                    (on-entry {}
                      (Send {:event :e :content (fn [_ _] [(ops/assign :x 1)])})
                      (log {:label "a" :expr (fn [_ _] [(ops/assign :x 1)])})))) => true
  "not from the array of a foreach"
  (runner/passes? (passes-when #(not (contains? % :x))
                    (on-entry {} (foreach {:array (fn [_ _] [(ops/assign :x 1)]) :item [:i]})))) => true)

;; -----------------------------------------------------------------------------
;; Transitions
;; -----------------------------------------------------------------------------

(defn- count-up [k] (script {:expr (fn [_ data] [(ops/assign k (inc (get data k 0)))])}))

(runner/async-specification "Transitions of two regions that both leave the parallel state"
  "run only the first one (W3C §3.13)"
  (runner/passes?
    (chart/statechart {}
      (state {:id :_root}
        (parallel {:id :p}
          (state {:id :r1} (transition {:event :go :target :s1} (count-up :first)))
          (state {:id :r2} (transition {:event :go :target :fail} (count-up :second))))
        (state {:id :s1}
          (transition {:cond (fn [_ data] (= [1 nil] [(:first data) (:second data)])) :target :pass})
          (transition {:target :fail}))
        (final {:id :pass})
        (final {:id :fail})))
    [:go]) => true)

;; -----------------------------------------------------------------------------
;; Sessions, queue, and charts
;; -----------------------------------------------------------------------------

(specification "A session that is started without an id"
  (let [env    (simple/simple-env)
        start! (fn [params] (sp/start! (::sc/processor env) env ::chart params))]
    (simple/register! env ::chart (chart/statechart {} (state {:id :s})))
    (let [a (::sc/session-id (start! {}))
          b (::sc/session-id (start! {}))]
      (assertions
        "gets one of its own"
        (some? a) => true
        (not= a b) => true
        "while a given id is used as it is"
        (::sc/session-id (start! {::sc/session-id :mine})) => :mine))))

(specification "An error in a block, when the environment is not strict"
  (let [boom   (fn [_ _] (throw (ex-info "boom" {})))
        after  (fn [processor failing]
                 (let [env (simple/simple-env {::sc/processor processor})]
                   (simple/register! env ::chart
                     (chart/statechart {}
                       (state {:id :s}
                         (on-entry {} failing (script {:expr (fn [_ _] [(ops/assign :after true)])}))
                         (transition {:event :error.execution}
                           (script {:expr (fn [_ {:keys [errors]}] [(ops/assign :errors (inc (or errors 0)))])})))))
                   (simple/start! env ::chart :s)
                   (-> (sp/get-working-memory (::sc/working-memory-store env) env :s)
                     ::wmdm/data-model
                     (select-keys [:after :errors]))))
        blocks [(script {:expr boom})
                (raise {:event :e :data boom})
                (Send {:event :e :content boom})
                (foreach {:array (fn [_ _] 42) :item [:i]})]]
    (assertions
      "leaves the rest of the block running, and is reported once (sync processor)"
      (mapv #(after (alg/new-processor) %) blocks) => (vec (repeat 4 {:after true :errors 1}))
      "also with the async processor"
      (mapv #(after (async/new-processor) %) blocks) => (vec (repeat 4 {:after true :errors 1})))))

(defn- recording-processor
  "An invocation processor for `:job` that adds `id` to the atom `log` when it starts something."
  [log id]
  (reify sp/InvocationProcessor
    (supports-invocation-type? [_ t] (= t :job))
    (start-invocation! [_ _ _] (swap! log conj id) true)
    (stop-invocation! [_ _ _] true)
    (forward-event! [_ _ _] true)))

(specification "Two invocation processors for the same type"
  (let [log (atom [])
        env (simple/simple-env {::sc/invocation-processors [(recording-processor log :first)
                                                            (recording-processor log :second)]})]
    (simple/register! env ::chart (chart/statechart {} (state {:id :s} (invoke {:id :j :type :job :src "x"}))))
    (simple/start! env ::chart :session)
    (assertions
      "the first one in the list is used"
      @log => [:first])))

(specification "The :origin of an event (W3C §5.10.1)"
  (let [origin-of (fn [request]
                    (let [q (mpq/new-queue)]
                      (sp/send! q {} (merge {:event :e :target :s} request))
                      (:origin (first (get @(:session-queues q) :s)))))]
    (assertions
      "is the one given"
      (origin-of {:origin :o :source-session-id :from}) => :o
      (origin-of {:origin :o}) => :o
      "else the session that sent it"
      (origin-of {:source-session-id :from}) => :from
      "else nothing"
      (origin-of {}) => nil)))

(specification "condition-node?"
  (let [c (chart/statechart {}
            (state {:id :choice} (transition {:target :one}) (transition {:target :events}))
            (state {:id :one} (transition {:target :events}))
            (state {:id :events} (transition {:event :e :target :one}) (transition {:target :one}))
            (state {:id :compound} (transition {:target :one}) (transition {:target :events}) (state {:id :inner})))]
    (assertions
      "is true for an atomic state with several transitions, none with an event"
      (chart/condition-node? c :choice) => true
      "and false if any part of that is missing"
      (mapv #(chart/condition-node? c %) [:one :events :compound]) => [false false false])))

;; -----------------------------------------------------------------------------
;; The async execution model
;; -----------------------------------------------------------------------------

(def ^:private op-log (atom []))

(defmethod lambda-async/run-async-op! ::note [_env {:keys [value data]}]
  (swap! op-log conj [value (data)])
  (p/resolved nil))

(defn- async-model
  "Returns [model env data-fn]."
  [options]
  (let [dm  (wmdm/new-flat-model)
        env {::sc/data-model         dm
             ::sc/context-element-id :ROOT
             ::sc/vwmem              (volatile! {::sc/session-id 1})}]
    (sp/update! dm env {:ops [(ops/assign :_event {:name :e :data {:n 1}})]})
    [(lambda-async/new-execution-model dm (mpq/new-queue) options) env
     (fn [] (dissoc (sp/current-data dm env) :_event))]))

(specification "The async execution model, for plain values"
  (component "expressions"
    (let [[model env data] (async-model {})]
      (assertions
        "a function gets the env and the data"
        (sp/run-expression! model env (fn [e d] {:same-env? (= e env) :name (-> d :_event :name)}))
        => {:same-env? true :name :e}
        "a value is returned as it is"
        (sp/run-expression! model env 42) => 42)
      (assertions
        "operations are applied, from a function and as literal data"
        (do (sp/run-expression! model env (fn [_ _] [(ops/assign :a 1)]))
            (sp/run-expression! model env [(ops/assign :b 2)])
            (data)) => {:a 1 :b 2}
        "but not if the raw result is wanted"
        (let [raw (assoc env ::sc/raw-result? true)]
          (sp/run-expression! model raw (fn [_ _] [(ops/assign :a 9)]))
          (sp/run-expression! model raw [(ops/assign :b 9)])
          (data)) => {:a 1 :b 2})))
  (component ":explode-event?"
    (let [[model env] (async-model {:explode-event? true})]
      (assertions
        "also passes the name and the data of the event"
        (sp/run-expression! model env (fn [_ _ event-name event-data] {:name event-name :data event-data}))
        => {:name :e :data {:n 1}}))))

(runner/async-specification "The async execution model, for a mix of plain and async operations"
  "runs every one, in order, and then gives the operations back"
  (let [[model env data] (async-model {})
        note   (fn [value] {:op ::note ::sc/async? true :value value :data data})
        result [(ops/assign :a 1) (note :one) (ops/assign :a 2) (note :two) (ops/assign :b 3)]]
    (reset! op-log [])
    (-> (sp/run-expression! model env (fn [_ _] result))
      (p/then (fn [v] [@op-log (data) (= v result)]))
      #?(:clj (p/await!))))
  => [[[:one {:a 1}] [:two {:a 2}]] {:a 2 :b 3} true])

;; -----------------------------------------------------------------------------
;; Multiplex
;; -----------------------------------------------------------------------------

(defn- drain! [{::sc/keys [event-queue] :as env}]
  (dotimes [_ 20] (sp/receive-events! event-queue env ep/standard-statechart-event-handler)))

(specification "A multiplex whose child throws while it starts"
  (let [errors (atom [])
        broken (reify sp/InvocationProcessor
                 (supports-invocation-type? [_ t] (= t :broken))
                 (start-invocation! [_ _ _] (throw (ex-info "no such job" {})))
                 (stop-invocation! [_ _ _] true)
                 (forward-event! [_ _ _] true))
        env    (update (mp/with-multiplex (simple/simple-env)) ::sc/invocation-processors conj broken)]
    (simple/register! env ::parent
      (chart/statechart {}
        (state {:id :active}
          (mux/multiplex {:id             :jobs
                          mo/child-type   :broken
                          mo/count        2
                          mo/child-params (fn [_ _ _] {})})
          (transition {:event :error.platform}
            (script {:expr (fn [_ data] (swap! errors conj (-> data :_event :data :invokeid)) nil)}))
          (transition {:event :done.invoke.jobs :target :done}))
        (state {:id :done})))
    (simple/start! env ::parent :parent)
    (drain! env)
    (assertions
      "reports each child"
      (count (distinct @errors)) => 2
      "and still finishes, so the parent can go on"
      (contains? (::sc/configuration (sp/get-working-memory (::sc/working-memory-store env) env :parent)) :done)
      => true)))

(specification "Stopping a multiplex"
  (let [env     (mp/with-multiplex (simple/simple-env))
        only    (filterv #(sp/supports-invocation-type? % mo/type) (::sc/invocation-processors env))
        without (assoc env ::sc/invocation-processors only
                  ::sc/vwmem (volatile! {::sc/session-id :parent}))]
    (swap! (:state (first only)) assoc :jobs {:children [] :child-type :gone})
    (assertions
      "works without a processor for its children or the aggregator"
      (sp/stop-invocation! (first only) without {:invokeid :jobs}) => true
      "and forgets it"
      @(:state (first only)) => {})))
