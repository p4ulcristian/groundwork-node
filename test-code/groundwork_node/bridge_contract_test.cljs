(ns groundwork-node.bridge-contract-test
  "The contract: groundwork-bridge's own browser sender asks a groundwork-node server and
   reads its answers, refusals and notes, as it does a Groundwork (JVM) server's."
  (:require ["node:http" :as http]
            [cljs.test :refer [async deftest is]]
            [groundwork-bridge.api :as bridge]
            [groundwork-node.api :as node]
            [groundwork-node.api-test :as t]))

(def shapes-by-name
  (update-vals (select-keys t/handlers [:servers/all :servers/one]) #(select-keys % [:params-shape :answer-shape :refusals])))

(deftest bridges-sender-reads-a-node-server
  (async done
    (let [answer! (node/make-http-answerer t/handlers t/options)
          server  (http/createServer (fn [req res] (answer! req res nil)))]
      (.listen server 0 "127.0.0.1"
               (fn []
                 (let [send! (bridge/make-http-sender (str "http://127.0.0.1:" (.-port (.address server)) "/msg")
                                                      shapes-by-name {:shaper t/shaper})]
                   (-> (send! {:servers/all {} :servers/one {:server/id 2}} {:headers {} :keep-alive? false})
                       (.then (fn [a]
                                (is (= [{:name "box"}] (:servers/all a)))
                                (is (= :server/unknown (get-in a [:servers/one :groundwork-steps/refused])))
                                (is (= {:servers/all {:tables ["servers"]}} (:groundwork-steps/notes a)))
                                (.close server) (done)))
                       (.catch (fn [e] (is false (str e)) (.close server) (done))))))))))
