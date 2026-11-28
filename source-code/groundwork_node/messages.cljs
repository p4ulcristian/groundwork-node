(ns groundwork-node.messages
  "Named messages answered on Node, as groundwork-bridge answers them on the JVM:
   {:orders/of-shop {:shop/id 7}} in, each name's handler from the table, its params
   turned by :params-shape (or :groundwork-steps/invalid before any step runs), its
   steps run (groundwork-steps: a step may return a promise), its answer turned out by
   :answer-shape, a refusal by the shape its handler's :refusals declare. Every refusal
   carries the message's request id; a bug (a step threw or its promise failed, no step
   answered, an answer or refusal that doesn't fit, an undeclared reason, a name no
   handler has) is written to the log and answered :groundwork-steps/failed. Notes a
   handler's steps leave at :groundwork-steps/notes go out beside the answers.

   A handler: {:params-shape … :answer-shape … :refusals {reason shape-or-nil} :steps […]}."
  (:require [groundwork-shaped-json.api :as shaped-json]
            [groundwork-steps.api :as steps]))

(def failed (steps/make-refusal :groundwork-steps/failed nil))

(defn- make-context [shaper log request message-name message-data]
  {:groundwork-steps/request      request
   :groundwork-steps/message-name message-name
   :groundwork-steps/message-data message-data
   :groundwork-steps/log          log
   :groundwork-steps/shaper       shaper})

(defn- params-in [shaper {:keys [params-shape]} json-data]
  (if params-shape
    (shaped-json/turn-json-data-into-shaped-data-or-errors shaper params-shape json-data)
    {:shaped-data json-data}))

(defn- answer-failed [log event data]
  (log :error event data)
  {:answer failed})

(defn- refusal-data-out
  "A refusal's data as JSON data by its reason's shape (groundwork-bridge.answers's
   turn-refusal-data-out): {:data …} or {:errors …}; a nil shape carries nil."
  [shaper shape data]
  (if (nil? shape)
    (if (nil? data) {:data nil} {:errors ["should be nil: this reason carries no data"]})
    (let [turned (shaped-json/turn-shaped-data-into-json-data-or-errors shaper shape data)]
      (if (contains? turned :errors) {:errors (:errors turned)} {:data (:json-data turned)}))))

(defn- answer-out [shaper log message-name {:keys [answer-shape]} answer]
  (if answer-shape
    (let [{:keys [json-data errors]} (shaped-json/turn-shaped-data-into-json-data-or-errors shaper answer-shape answer)]
      (if errors
        (answer-failed log :groundwork-node/answer-unfit {:groundwork-steps/message-name message-name :errors errors})
        {:answer json-data}))
    {:answer answer}))

(defn- refusal-out [shaper log message-name {:keys [refusals]} {reason :groundwork-steps/refused data :groundwork-steps/data}]
  (if-not (contains? refusals reason)
    (answer-failed log :groundwork-node/undeclared-refusal {:groundwork-steps/message-name message-name :groundwork-steps/refused reason})
    (let [turned (refusal-data-out shaper (get refusals reason) data)]
      (if (contains? turned :errors)
        (answer-failed log :groundwork-node/refusal-unfit {:groundwork-steps/message-name message-name :groundwork-steps/refused reason :errors (:errors turned)})
        (do (log :info :groundwork-node/refused {:groundwork-steps/message-name message-name :groundwork-steps/refused reason})
            {:answer (steps/make-refusal reason (:data turned))})))))

(defn- ended [shaper log message-name handler context]
  (let [answer (:groundwork-steps/answer context)]
    (assoc (cond
             (not (steps/does-context-have-answer? context))
             (answer-failed log :groundwork-node/no-step-answered {:groundwork-steps/message-name message-name})
             (steps/is-error-answer? answer) (refusal-out shaper log message-name handler answer)
             :else (answer-out shaper log message-name handler answer))
           :notes (:groundwork-steps/notes context))))

(defn- run-handler
  "A promise of {:answer … :notes …} for one name; never rejected."
  [shaper log handler request message-name json-data]
  (let [{:keys [shaped-data errors]} (params-in shaper handler json-data)]
    (if errors
      (js/Promise.resolve {:answer (steps/make-refusal :groundwork-steps/invalid {:errors errors})})
      (-> (js/Promise.resolve nil)
          (.then #(steps/run-steps-until-answered (:steps handler) (make-context shaper log request message-name shaped-data)))
          (.then #(ended shaper log message-name handler %))
          (.catch #(answer-failed log :groundwork-node/handler-failed {:groundwork-steps/message-name message-name :error %}))))))

(defn- run-named
  "A promise of [name {:answer :notes}], a refusal carrying the request id."
  [shaper log request-id handlers request [message-name json-data]]
  (-> (if-let [handler (get handlers message-name)]
        (run-handler shaper log handler request message-name json-data)
        (do (log :warn :groundwork-node/no-handler {:groundwork-steps/message-name message-name})
            (js/Promise.resolve {:answer failed})))
      (.then (fn [{:keys [answer] :as result}]
               [message-name (cond-> result
                               (steps/is-error-answer? answer) (assoc-in [:answer :groundwork-steps/request-id] request-id))]))))

(defn answer-named-messages
  "A promise of the answer to message (names -> JSON data): the same names, each with its
   answer or a refusal, and :groundwork-steps/notes beside them when a handler has notes."
  [shaper log handlers request message]
  (let [request-id (str (random-uuid))
        log        (fn [level event data] (log level event (assoc data :request-id request-id)))]
    (-> (js/Promise.all (into-array (map #(run-named shaper log request-id handlers request %) message)))
        (.then (fn [pairs]
                 (let [results (into {} pairs)
                       notes   (into {} (keep (fn [[n {:keys [notes]}]] (when notes [n notes]))) results)]
                   (cond-> (update-vals results :answer)
                     (seq notes) (assoc :groundwork-steps/notes notes))))))))
