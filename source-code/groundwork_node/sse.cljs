(ns groundwork-node.sse
  "sse lines on Node: a server stream (Server-Sent Events), the same lines
   groundwork-bridge's JVM server opens, so its browser `open-sse-line!`
   reads a Node server as it reads a Groundwork one. The browser opens one
   GET per tab; the answer stays open, and each named message is a few lines
   written into it. The first lines say how long the browser waits before
   it reopens a broken line; a comment line every :ping-every-ms keeps
   proxies from cutting it:

     retry: 3000

     id: 17
     data: {\"groundwork-live-updates/changed\":{\"table\":\"orders\"}}

   A browser that reconnects sends the last id it got as Last-Event-ID; the
   line has it under :groundwork-node/last-event-id. A browser leaving is
   seen when its request closes; a write to a socket that is gone closes
   the line too."
  (:require [clojure.string :as str]
            [groundwork-shaped-json.api :as shaped-json]))

(defn make-sse-lines
  "A server's open sse lines, so a stop closes them and they can be
   counted; once stopping, a line that opens is closed at once."
  []
  (atom {:open #{} :stopping? false}))

(defn is-line-open? [line] (not @(:groundwork-node/closed? line)))

(defn count-open-lines [lines] (count (:open @lines)))

(defn close-sse-line!
  "Closes the line once: its pings stop, the answer ends, on-sse-close runs."
  [line]
  ((:groundwork-node/close! line)))

(defn close-every-sse-line!
  "A stop: every open line is closed, and any that opens after."
  [lines]
  (swap! lines assoc :stopping? true)
  (run! close-sse-line! (:open @lines)))

(defn turn-message-into-sse-text
  "A named message and its id (nil for none) as the lines of one sse event,
   written by the shaper: \"id: 17\\ndata: {…}\\n\\n\"."
  [shaper message id]
  (str (when (some? id) (str "id: " id "\n"))
       (str/join (map #(str "data: " % "\n") (str/split-lines (shaped-json/turn-data-into-json-text shaper message))))
       "\n"))

(defn- write! [line text]
  (let [^js res (:groundwork-node/response line)]
    (try (.write res text) true
         (catch :default _ (close-sse-line! line) false))))

(defn send-message-on-sse-line!
  "Writes a named message, with its id (nil for none), on an open line; an
   id comes back as Last-Event-ID when the browser reconnects. Whether the
   line was open."
  [line message id]
  (and (is-line-open? line)
       (write! line (turn-message-into-sse-text (:groundwork-node/shaper line) message id))))

(def ^:private stream-headers
  #js {"content-type" "text/event-stream" "cache-control" "no-cache" "x-accel-buffering" "no" "connection" "close"})

(defonce ^:private next-id (atom 0))

(defn make-sse-answerer
  "(fn [req res request]) that opens a line and keeps it open. options, every
   key checked by the caller (groundwork-node.api): :shaper, :log,
   :lines (make-sse-lines), :ping-every-ms, :sse-reconnect-after-ms,
   :on-sse-open and :on-sse-close ((f line) or nil)."
  [{:keys [shaper log lines ping-every-ms sse-reconnect-after-ms on-sse-open on-sse-close]}]
  (fn [^js req ^js res request]
    (if (not= "GET" (.-method req))
      (do (.writeHead res 405 #js {"content-type" "text/plain; charset=utf-8" "allow" "GET"}) (.end res "GET only"))
      (let [closed? (atom false)
            timer (atom nil)
            line-ref (atom nil)
            close! (fn []
                     (when (compare-and-set! closed? false true)
                       (some-> @timer js/clearInterval)
                       (swap! lines update :open disj @line-ref)
                       (try (.end res) (catch :default _ nil))
                       (when on-sse-close
                         (try (on-sse-close @line-ref)
                              (catch :default e (log :error :groundwork-node/sse-close-failed {:error (.-message e)}))))))
            line {:groundwork-node/id            (swap! next-id inc)
                  :groundwork-node/request       request
                  :groundwork-node/last-event-id (aget (.-headers req) "last-event-id")
                  :groundwork-node/shaper        shaper
                  :groundwork-node/response      res
                  :groundwork-node/closed?       closed?
                  :groundwork-node/close!        close!}]
        (reset! line-ref line)
        (.writeHead res 200 stream-headers)
        (when-let [socket (.-socket req)] (.setTimeout socket 0) (.setNoDelay socket true))
        (swap! lines update :open conj line)
        (.on req "close" close!)
        (.on res "error" close!)
        (if (:stopping? @lines)
          (close!)
          (when (write! line (str "retry: " sse-reconnect-after-ms "\n\n"))
            (reset! timer (js/setInterval #(write! line ": ping\n\n") ping-every-ms))
            (when (and on-sse-open (is-line-open? line))
              (try (on-sse-open line)
                   (catch :default e (log :error :groundwork-node/sse-open-failed {:error (.-message e)}))))))))))
