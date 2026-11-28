(ns groundwork-node.api-test
  "groundwork-node on node: named messages answered by a handler table, over a real
   node:http server, as groundwork-bridge answers them on the JVM."
  (:require ["node:http" :as http]
            [cljs.test :refer [async deftest is]]
            [groundwork-node.api :as node]
            [groundwork-shaped-json.api :as shaped-json]
            [groundwork-steps.api :as steps]))

(def shaper (shaped-json/make-shaper-from-settings {:most-shapes-kept 100 :most-keys-kept 1000 :exact-decimals nil}))
(def logged (atom []))
(defn- log [level event data] (swap! logged conj [level event]))
(def options {:shaper shaper :log log :max-body-bytes 10000})

(def handlers
  {:servers/all     {:params-shape nil :answer-shape [:vector [:map [:name :string]]] :refusals {}
                     :steps [{:name :read :enter (fn [c] (js/Promise.resolve (assoc c :rows [{:name "box"}])))}
                             {:name :answer :enter (fn [c] (-> (steps/add-answer-to-context c (:rows c))
                                                               (assoc :groundwork-steps/notes {:tables ["servers"]})))}]}
   :servers/one     {:params-shape [:map [:server/id :int]] :answer-shape nil :refusals {:server/unknown nil}
                     :steps [{:name :find :enter (fn [c] (if (= 1 (get-in c [:groundwork-steps/message-data :server/id]))
                                                           (steps/add-answer-to-context c {:name "box"})
                                                           (steps/refuse c :server/unknown nil)))}]}
   :servers/broken  {:params-shape nil :answer-shape nil :refusals {}
                     :steps [{:name :boom :enter (fn [_] (js/Promise.reject (js/Error. "db down")))}]}
   :servers/leaky   {:params-shape nil :answer-shape [:map [:name :string]] :refusals {}
                     :steps [{:name :leak :enter #(steps/add-answer-to-context % {:name "box" :password "x"})}]}})

(defn- answer [message] (node/answer-message handlers nil message options))

(deftest a-name-is-answered-with-its-notes
  (async done
    (.then (answer {:servers/all {}})
           (fn [a]
             (is (= [{:name "box"}] (:servers/all a)) "an async step's rows")
             (is (= {:servers/all {:tables ["servers"]}} (:groundwork-steps/notes a)))
             (done)))))

(deftest params-are-checked-and-refusals-are-named
  (async done
    (.then (answer {:servers/one {:server/id 2} :servers/all {}})
           (fn [a]
             (is (= :server/unknown (get-in a [:servers/one :groundwork-steps/refused])))
             (is (string? (get-in a [:servers/one :groundwork-steps/request-id])) "a refusal carries the request id")
             (is (= [{:name "box"}] (:servers/all a)) "each name runs apart")
             (.then (answer {:servers/one {:server/id "x"}})
                    (fn [b]
                      (is (= :groundwork-steps/invalid (get-in b [:servers/one :groundwork-steps/refused])))
                      (done)))))))

(deftest bugs-are-failed-and-logged
  (async done
    (reset! logged [])
    (.then (answer {:servers/broken {} :servers/leaky {} :servers/nobody {}})
           (fn [a]
             (is (= :groundwork-steps/failed (get-in a [:servers/broken :groundwork-steps/refused])) "a rejected step")
             (is (= :groundwork-steps/failed (get-in a [:servers/leaky :groundwork-steps/refused])) "an answer with a key its shape doesn't name never goes out")
             (is (= :groundwork-steps/failed (get-in a [:servers/nobody :groundwork-steps/refused])) "a name no handler has")
             (is (some #{[:error :groundwork-node/handler-failed]} @logged))
             (done)))))

(deftest bad-handlers-are-refused-at-once
  (is (thrown? js/Error (node/make-http-answerer {:x/y {:steps []}} options)))
  (is (thrown? js/Error (node/make-http-answerer handlers (dissoc options :log)))))

(deftest over-node-http
  (async done
    (let [answer! (node/make-http-answerer handlers options)
          server  (http/createServer (fn [req res] (answer! req res {:who "test"})))]
      (.listen server 0 "127.0.0.1"
               (fn []
                 (let [url (str "http://127.0.0.1:" (.-port (.address server)) "/msg")]
                   (-> (js/fetch url #js {:method "POST" :headers #js {"content-type" "application/json"}
                                          :body (shaped-json/turn-data-into-json-text shaper {:servers/one {:server/id 1}})})
                       (.then (fn [r] (is (= 200 (.-status r))) (.text r)))
                       (.then (fn [t]
                                (is (= {:servers/one {:name "box"}} (shaped-json/turn-json-text-into-data shaper t)))
                                (js/fetch url #js {:method "POST" :body "[1,2]"})))
                       (.then (fn [r] (is (= 400 (.-status r)) "not a JSON object")
                                (js/fetch url #js {:method "GET"})))
                       (.then (fn [r] (is (= 405 (.-status r)))
                                (js/fetch url #js {:method "POST" :body (apply str (repeat 20000 "x"))})))
                       (.then (fn [r] (is (= 413 (.-status r))) (.close server) (done)))
                       (.catch (fn [e] (is false (str e)) (.close server) (done))))))))))
