(ns com.fulcrologic.statecharts.event-queue.manually-polled-queue-delivery-spec
  (:require
    [com.fulcrologic.statecharts.event-queue.manually-polled-queue :as mpq]
    [com.fulcrologic.statecharts.protocols :as sp]
    [com.fulcrologic.statecharts.util :as util]
    [fulcro-spec.core :refer [=> assertions behavior specification]]))

(defn- send-at!
  "Sends `request` to session 1 (by default) of `queue` at time `ms`."
  [queue ms request]
  (with-redefs [util/now-ms (constantly ms)]
    (sp/send! queue {} (merge {:target 1 :source-session-id 1} request))))

(defn- receive-at!
  "Returns the names of the events that `queue` delivers at time `ms`."
  [queue ms]
  (let [seen (atom [])]
    (with-redefs [util/now-ms (constantly ms)]
      (sp/receive-events! queue {} (fn [_ {:keys [name]}] (swap! seen conj name))))
    @seen))

(specification "Delivery order"
  (let [queue (mpq/new-queue)]
    (send-at! queue 100 {:event :late :delay 30})
    (send-at! queue 100 {:event :early :delay 10})
    (send-at! queue 120 {:event :immediate})
    (assertions
      "events that are due in the same poll arrive in the order they became due"
      (receive-at! queue 200) => [:early :immediate :late]))
  (let [queue (mpq/new-queue)]
    (send-at! queue 100 {:event :a :delay 0})
    (send-at! queue 100 {:event :b})
    (send-at! queue 100 {:event :c :delay 0})
    (assertions
      "events sent without a delay arrive in the order they were sent, whether that is a missing delay or 0"
      (receive-at! queue 100) => [:a :b :c])))

(specification "next-event-time"
  (let [queue (mpq/new-queue)]
    (assertions
      "is nil when nothing is queued"
      (mpq/next-event-time queue 1) => nil)
    (send-at! queue 100 {:event :late :delay 30})
    (send-at! queue 100 {:event :early :delay 10})
    (send-at! queue 100 {:event :other :target 2 :delay 5})
    (assertions
      "is when the earliest event of that session is due"
      (mpq/next-event-time queue 1) => 110)))

(specification "cancel!"
  (let [queue (mpq/new-queue)]
    (send-at! queue 100 {:event :mine :send-id :x :target 2 :delay 10})
    (send-at! queue 100 {:event :not-mine :send-id :x :source-session-id 3 :delay 10})
    (send-at! queue 100 {:event :other-id :send-id :y :delay 10})
    (send-at! queue 100 {:event :no-id :delay 10})
    (sp/cancel! queue {} 1 nil)
    (behavior "for the send-id :x of session 1"
      (sp/cancel! queue {} 1 :x)
      (assertions
        "cancels what session 1 sent, whoever the target is, and nothing else"
        (set (receive-at! queue 200)) => #{:not-mine :other-id :no-id}))))
