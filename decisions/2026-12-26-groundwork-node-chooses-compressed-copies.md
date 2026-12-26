# groundwork-node chooses a built file's compressed copy

> The user's decision, 2026-12-26: smaller downloads belong to Groundwork, for its JVM servers and its Node ones.

**Decision:** `choose-compressed-copy` answers which copy a release wrote beside a built file a request gets: `file.br`, else `file.gz`, else the file itself, by the request's Accept-Encoding, read by its grammar as groundwork-bridge reads it on the JVM.

**Why:** groundwork-browser-build writes the copies for every app; groundwork-bridge sends them on the JVM, and a Node app had to compress each file itself as it went out, at a weaker level.

**The price:** the choice only. The app still sends the file, with its own headers, caching and paths.

**Instead of:**
- **a whole file server here**: groundwork-node has no server of its own, and Claudia's file answers carry its own security headers and its own answer for a script an old page asks for
