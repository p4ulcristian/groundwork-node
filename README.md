# groundwork-node

Groundwork's server half on Node: named messages come in, a handler's steps
answer them, the answers go out, under the same contract
[groundwork-bridge](https://github.com/p4ulcristian/groundwork-bridge) keeps on
the JVM. So groundwork-bridge's browser sender and
[groundwork-screens](https://github.com/p4ulcristian/groundwork-screens) talk to a
Node server as they talk to a Groundwork one (a test proves it with bridge's own
sender). ClojureScript only.

Small on purpose: no server, rate limits or metrics of its own. The app's
`node:http` server hands it its requests; the app's login sits in front.

```clojure
io.github.p4ulcristian/groundwork-node {:git/tag "v0.1.0" :git/sha "2a9aa3f"}
```

Needs [groundwork-steps](https://github.com/p4ulcristian/groundwork-steps) v0.2.0
(a step may return a promise), groundwork-shaped-json (params in, answers out, as
the browser reads them) and malli.

```clojure
(require '[groundwork-node.api :as node]
         '[groundwork-steps.api :as steps])

(def handlers
  {:servers/all {:params-shape nil
                 :answer-shape [:vector [:map [:name :string]]]   ; a key it doesn't name never goes out
                 :refusals     {}                                 ; reason -> shape of its data, nil for none
                 :steps        [{:name  :read
                                 :enter (fn [context]                    ; may return a promise
                                          (.then (read-servers!) #(steps/add-answer-to-context context %)))}]}})

(def answer! (node/make-http-answerer handlers {:shaper shaper :log log :max-body-bytes 1048576}))

;; in the app's node:http request handler, at its address:
(answer! req res {:person person})   ; the steps find it at :groundwork-steps/request
```

## The api

| name | does |
|---|---|
| `make-http-answerer` | `(fn [req res request])`: answers a POST of a named message, 200 with the answer; 405, 413 (over `:max-body-bytes`), 400 (not a JSON object). Handlers and options checked once |
| `answer-message` | a promise of the answer to a message, as data; never rejected |
| `answer-text` | a promise of the JSON text answering a message's JSON text: for any line the app has (a websocket) |
| `handler-shape` `options-shape` `check-handlers!` | the shapes, checked |

The answer: the same names, each with its handler's answer or a refusal
(`{:groundwork-steps/refused reason :groundwork-steps/data … :groundwork-steps/request-id …}`),
and `:groundwork-steps/notes` beside them when a handler's steps left notes. A bug
(a step threw or its promise failed, no step answered, an answer or refusal that
doesn't fit its shape, an undeclared reason, a name no handler has) is logged and
answered `:groundwork-steps/failed`.

Tests, on node: `npm install && npx shadow-cljs compile test`.
