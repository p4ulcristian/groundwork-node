(ns groundwork-node.api
  "Groundwork's server half on Node: named messages answered by a handler table, the same
   contract groundwork-bridge keeps on the JVM, so groundwork-bridge's browser sender and
   groundwork-screens talk to a Node server as they talk to a Groundwork one. Small on
   purpose: no rate limits, metrics or server of its own; the app's node:http server
   hands it its requests, and the app's own login sits in front.

     (def handlers {:system/servers {:params-shape nil :answer-shape nil :refusals {}
                                     :steps [{:name :read :enter (fn [c] (.then (read!) #(steps/add-answer-to-context c %)))}]}})
     (def answer! (node/make-http-answerer handlers {:shaper shaper :log log :max-body-bytes 1048576}))
     ;; in the app's node:http request handler, for its address:
     (answer! req res request)   ; request: what the steps get at :groundwork-steps/request"
  (:require [groundwork-node.messages :as messages]
            [groundwork-shaped-json.api :as shaped-json]
            [malli.core :as malli]
            [malli.error :as malli-error]))

(def handler-shape
  "A handler: its shapes (nil: data passes as it is), the refusals its steps may give
   (reason -> shape of its data, nil for none) and its steps."
  [:map {:closed true}
   [:params-shape :any]
   [:answer-shape :any]
   [:refusals [:map-of :qualified-keyword :any]]
   [:steps [:sequential [:map [:name :keyword] [:enter fn?]]]]])

(def options-shape
  "The answerer's options, every key required: the app's shaper (groundwork-shaped-json),
   its log, (fn [level event data]), and the largest body a POST may carry."
  [:map {:closed true}
   [:shaper map?]
   [:log fn?]
   [:max-body-bytes pos-int?]])

(defn- check! [shape value kind]
  (when-let [e (malli/explain shape value)]
    (throw (ex-info (str "groundwork-node: bad " (name kind) ": " (pr-str (malli-error/humanize e)))
                    {:type (keyword "groundwork-node" (str "bad-" (name kind))) :errors (malli-error/humanize e)}))))

(defn check-handlers!
  "Throws :groundwork-node/bad-handlers when a handler doesn't fit handler-shape."
  [handlers]
  (check! [:map-of :qualified-keyword handler-shape] handlers :handlers))

(defn answer-message
  "A promise of the answer to message, names -> JSON data, as data (names -> answer,
   :groundwork-steps/notes beside); never rejected. request is what the steps find at
   :groundwork-steps/request (nil for none)."
  [handlers request message {:keys [shaper log] :as options}]
  (check-handlers! handlers)
  (check! options-shape options :options)
  (messages/answer-named-messages shaper log handlers request message))

(defn answer-text
  "A promise of the JSON text answering a message's JSON text: for any line the app has (a
   websocket's frame, a test). Text that isn't a JSON object is answered nil."
  [handlers request text {:keys [shaper] :as options}]
  (let [message (try (shaped-json/turn-json-text-into-data shaper text) (catch :default _ nil))]
    (if (map? message)
      (.then (answer-message handlers request message options) #(shaped-json/turn-data-into-json-text shaper %))
      (js/Promise.resolve nil))))

(defn- read-body
  "A promise of the request's body as text, or of nil when it is longer than most bytes (the
   rest is read and dropped, so the asker still gets the 413)."
  [^js req most]
  (js/Promise.
   (fn [done _]
     (let [chunks #js [] size (atom 0)]
       (.on req "data" (fn [^js c]
                         (swap! size + (.-length c))
                         (when (<= @size most) (.push chunks c))))
       (.on req "end" #(done (when (<= @size most) (.toString (js/Buffer.concat chunks) "utf8"))))
       (.on req "error" #(done nil))))))

(defn- send! [^js res status text]
  (.writeHead res status #js {"content-type" "application/json; charset=utf-8" "cache-control" "no-store"})
  (.end res text))

(defn make-http-answerer
  "(fn [req res request]) answering a POST of a named message on a node:http request: 200
   with the answer as JSON; 405 for another method, 413 for a body over :max-body-bytes, 400
   for one that isn't a JSON object. The handlers and options are checked here, once."
  [handlers options]
  (check-handlers! handlers)
  (check! options-shape options :options)
  (let [{:keys [shaper log max-body-bytes]} options]
    (fn [^js req ^js res request]
      (if (not= "POST" (.-method req))
        (send! res 405 "{\"error\":\"POST a named message\"}")
        (-> (read-body req max-body-bytes)
            (.then (fn [text]
                     (if (nil? text)
                       (send! res 413 "{\"error\":\"too big\"}")
                       (let [message (try (shaped-json/turn-json-text-into-data shaper text) (catch :default _ nil))]
                         (if-not (map? message)
                           (send! res 400 "{\"error\":\"not a JSON object\"}")
                           (.then (messages/answer-named-messages shaper log handlers request message)
                                  #(send! res 200 (shaped-json/turn-data-into-json-text shaper %))))))))
            (.catch (fn [e] (log :error :groundwork-node/http-failed {:error e})
                      (when-not (.-headersSent res) (send! res 500 "{\"error\":\"failed\"}")))))))))
