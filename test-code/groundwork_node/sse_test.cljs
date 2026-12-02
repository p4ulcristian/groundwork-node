(ns groundwork-node.sse-test
  "sse lines: groundwork-bridge's own browser open-sse-line! reads a groundwork-node line
   (EventSource from the eventsource package, as node has none of its own), and the
   server keeps count, closes, and refuses what isn't a GET."
  (:require ["eventsource" :as EventSource]
            ["node:http" :as http]
            [cljs.test :refer [async deftest is]]
            [groundwork-bridge.api :as bridge]
            [groundwork-node.api :as node]
            [groundwork-node.api-test :as t]))

(set! (.-EventSource js/globalThis) EventSource)

(def shapes-by-name
  {:chat/said {:params-shape nil :answer-shape [:map {:closed true} [:text :string]] :refusals {}}})

(defn- options [lines on-open on-close]
  {:shaper t/shaper :log (fn [& _]) :lines lines :ping-every-ms 50 :sse-reconnect-after-ms 1000
   :on-sse-open on-open :on-sse-close on-close})

(deftest options-are-checked
  (is (thrown-with-msg? js/Error #"bad sse-options" (node/make-sse-answerer {:shaper t/shaper})))
  (is (thrown-with-msg? js/Error #"bad sse-options"
                        (node/make-sse-answerer (assoc (options (node/make-sse-lines) nil nil) :ping-every-ms 0)))))

(deftest the-text-of-a-message
  (is (= "id: 7\ndata: {\"chat/said\":{\"text\":\"hi\"}}\n\n"
         (groundwork-node.sse/turn-message-into-sse-text t/shaper {:chat/said {:text "hi"}} 7)))
  (is (= "data: {\"chat/said\":{\"text\":\"a\\nb\"}}\n\n"
         (groundwork-node.sse/turn-message-into-sse-text t/shaper {:chat/said {:text "a\nb"}} nil))))

(deftest bridges-browser-line-reads-a-node-line
  (async done
    (let [lines (node/make-sse-lines)
          closed (atom 0)
          open-line! (node/make-sse-answerer
                      (options lines
                               (fn [line]
                                 (is (= {:who "me"} (:groundwork-node/request line)))
                                 (is (true? (node/send-message-on-sse-line! line {:chat/said {:text "hello"}} 1))))
                               (fn [_] (swap! closed inc))))
          server (http/createServer (fn [req res] (open-line! req res {:who "me"})))
          finish (fn [browser-line]
                   (bridge/close-sse-line! browser-line)
                   (js/setTimeout (fn []
                                    (is (= 0 (node/count-open-lines lines)))
                                    (is (= 1 @closed))
                                    (.close server) (done))
                                  300))]
      (.listen server 0 "127.0.0.1"
               (fn []
                 (let [url (str "http://127.0.0.1:" (.-port (.address server)) "/sse")
                       browser-line (atom nil)]
                   (reset! browser-line
                           (bridge/open-sse-line! url shapes-by-name
                                                  {:chat/said (fn [said]
                                                                (is (= {:text "hello"} said))
                                                                (is (= 1 (node/count-open-lines lines)))
                                                                (finish @browser-line))}
                                                  {:shaper t/shaper :on-open nil :on-break nil :reconnect-after-ms 1000}))))))))

(deftest a-stop-closes-every-line-and-a-post-is-refused
  (async done
    (let [lines (node/make-sse-lines)
          open-line! (node/make-sse-answerer (options lines nil nil))
          server (http/createServer (fn [req res] (open-line! req res nil)))]
      (.listen server 0 "127.0.0.1"
               (fn []
                 (let [port (.-port (.address server))]
                   (.end (http/request #js {:host "127.0.0.1" :port port :method "POST" :path "/sse"}
                                       (fn [^js r] (is (= 405 (.-statusCode r))) (.resume r))))
                   (http/get (str "http://127.0.0.1:" port "/sse")
                             (fn [^js r]
                               (is (= "text/event-stream" (aget (.-headers r) "content-type")))
                               (.once r "data" (fn [chunk]
                                                 (is (= "retry: 1000\n\n" (str chunk)))
                                                 (js/setTimeout
                                                  (fn []
                                                    (is (= 1 (node/count-open-lines lines)))
                                                    (node/close-every-sse-line! lines)
                                                    (is (= 0 (node/count-open-lines lines)))
                                                    (.on r "end" (fn [] (.close server) (done))))
                                                  20)))))))))))
