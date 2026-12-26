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
io.github.p4ulcristian/groundwork-node {:git/tag "v0.3.0" :git/sha "9c0179b"}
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
| `choose-compressed-copy` | a promise of the copy a release wrote beside a built file ([groundwork-browser-build](https://github.com/p4ulcristian/groundwork-browser-build)'s `file.br`, `file.gz`) that a request's Accept-Encoding takes, Brotli first: `{:file :coding :varies?}`, `:file` nil for the file itself, `:varies?` when the answer needs `vary: accept-encoding`; the app sends it, with its own headers |
| `make-sse-lines` `make-sse-answerer` | sse lines, groundwork-bridge's server stream: `(fn [req res request])` for a GET at the app's sse address; `retry:` first, a ping every `:ping-every-ms`, `:on-sse-open` / `:on-sse-close` with the line; every option required (`sse-options-shape`), checked once |
| `send-message-on-sse-line!` `is-line-open?` `close-sse-line!` `close-every-sse-line!` `count-open-lines` | the server writes a named message on a line by itself (with an id, or nil), closes one, closes all at a stop, counts them |

sse lines are the lines bridge's JVM server writes, byte for byte, so bridge's browser
`open-sse-line!` reads them (a test proves it): `retry: n`, then each message as
`id:` and `data:` lines of the shaped JSON, and `: ping` while quiet. A line is a map:
`:groundwork-node/request` (what the app passed), `:groundwork-node/last-event-id` (the
browser's after a reconnect), `:groundwork-node/id`. This is what
[groundwork-live-updates](https://github.com/p4ulcristian/groundwork-live-updates)'s Node
half tells its changes on.

The answer: the same names, each with its handler's answer or a refusal
(`{:groundwork-steps/refused reason :groundwork-steps/data … :groundwork-steps/request-id …}`),
and `:groundwork-steps/notes` beside them when a handler's steps left notes. A bug
(a step threw or its promise failed, no step answered, an answer or refusal that
doesn't fit its shape, an undeclared reason, a name no handler has) is logged and
answered `:groundwork-steps/failed`.

Tests, on node: `npm install && npx shadow-cljs compile test`.
