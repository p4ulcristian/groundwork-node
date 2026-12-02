# groundwork-node opens sse lines

2026-12-02. A Node app had named messages but no server stream: groundwork-live-updates
tells its changes on sse lines, and its server half was JVM-only, so a Groundwork app on
Node (Sentinel) couldn't ring its screens.

groundwork-node now opens the same sse lines groundwork-bridge's JVM server opens, byte
for byte (`retry:`, `id:` + `data:` of the shaped JSON, `: ping`), so bridge's browser
`open-sse-line!` reads either. Like the JVM side it keeps the open lines for a stop and a
count, and hands each line to the app's `:on-sse-open` / `:on-sse-close`; the app decides
what goes on them. No queue per line: Node writes on one thread, and a slow socket is
buffered by node:http.
