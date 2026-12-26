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
     (answer! req res request)   ; request: what the steps get at :groundwork-steps/request

   And sse lines, the server stream groundwork-bridge's browser open-sse-line! reads:

     (def lines (node/make-sse-lines))
     (def open-line! (node/make-sse-answerer {:shaper shaper :log log :lines lines :ping-every-ms 15000
                                              :sse-reconnect-after-ms 3000 :on-sse-open remember! :on-sse-close forget!}))
     (open-line! req res request)                       ; at the app's sse address
     (node/send-message-on-sse-line! line {:chat/said {:text \"hi\"}} nil)

   And the compressed copy of a built file, for the app's own file answers:

     (node/choose-compressed-copy \"out/web/js/main.09AC.js\" (aget (.-headers req) \"accept-encoding\"))"
  (:require [groundwork-node.files :as files]
            [groundwork-node.messages :as messages]
            [groundwork-node.sse :as sse]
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

(def choose-compressed-copy
  "(choose-compressed-copy file accept-encoding): a promise of the copy a release wrote
   beside a built file (file.br, else file.gz) that a request takes, {:file :coding
   :varies?} (groundwork-node.files)."
  files/choose-compressed-copy)

;; -----------------------------------------------------------------------------
;; sse lines

(def sse-options-shape
  "make-sse-answerer's options, every key required: the app's shaper and log; the lines
   (make-sse-lines) it keeps open, for a stop and a count; how often a quiet line is pinged;
   how long a browser waits before it reopens a broken line (sent first, as retry:); and
   (f line) when a line opens and once when it closes, or nil."
  [:map {:closed true}
   [:shaper map?]
   [:log fn?]
   [:lines some?]
   [:ping-every-ms pos-int?]
   [:sse-reconnect-after-ms pos-int?]
   [:on-sse-open [:maybe fn?]]
   [:on-sse-close [:maybe fn?]]])

(defn make-sse-lines
  "A server's open sse lines: handed to make-sse-answerer; closed at a stop by
   close-every-sse-line!, counted by count-open-lines."
  []
  (sse/make-sse-lines))

(defn make-sse-answerer
  "(fn [req res request]) opening an sse line on a node:http GET (405 for another method)
   and keeping it open: retry: first, a ping every :ping-every-ms, (on-sse-open line), and
   (on-sse-close line) once when the browser leaves or the server closes it. The line is a
   map: :groundwork-node/request (what the app passed), :groundwork-node/last-event-id
   (the browser's Last-Event-ID after a reconnect, or nil), :groundwork-node/id (unique per
   line). Options checked here, once (sse-options-shape)."
  [options]
  (check! sse-options-shape options :sse-options)
  (sse/make-sse-answerer options))

(defn send-message-on-sse-line!
  "Writes a named message on an open line, by the shaper the line keeps, with its id (nil
   for none). Whether the line was open."
  [line message id]
  (sse/send-message-on-sse-line! line message id))

(defn is-line-open? [line] (sse/is-line-open? line))
(defn close-sse-line! [line] (sse/close-sse-line! line))
(defn close-every-sse-line! [lines] (sse/close-every-sse-line! lines))
(defn count-open-lines [lines] (sse/count-open-lines lines))
