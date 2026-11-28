# groundwork-node is a small library beside groundwork-bridge

> The user's decision, 2026-11-28 (Groundwork for apps beyond Iron Rainbow: Claudia, whose servers run on Node). Since v0.1.0.

**Decision:** Groundwork's server half on Node is its own small library. It keeps groundwork-bridge's contract (named messages in, the same names out with answers, named refusals with a request id, notes beside them) and shares groundwork-steps and groundwork-shaped-json with it, but none of its code: no server, rate limits or metrics. The app's node:http server hands it requests.

**Why:** the contract is what makes the browser half (bridge's sender, groundwork-screens) work against a server; Jetty, limits and metrics are how the JVM serves it. Splitting groundwork-bridge into shared and JVM halves would risk Iron Rainbow for what a few hundred lines on Node do. A test asks it with groundwork-bridge's own browser sender, so the two can't drift apart unseen.

**Instead of:**
- **groundwork-bridge's core moved to .cljc:** every JVM app's server changes for a Node one
- **a port of all of Groundwork:** access, Postgres, live-updates stay JVM; a Node app has its own login and store
