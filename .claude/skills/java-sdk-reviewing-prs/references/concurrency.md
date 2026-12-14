# Concurrency

The angle that holds each result to one answer under any interleaving, and each blocking or
asynchronous call to its caller's control: the thread-safety of what the change lets two threads
reach, locks taken as `CLAUDE.md`'s conventions require (`ReentrantLock`, never `synchronized`),
`Thread.interrupt()` honoured by each blocking call, cancellation in both directions across the
transports and the async adapters, and the order of steps, callbacks, events and closes. It loads
`java-sdk-designing-code` and `java-sdk-verifying-changes`.

1. List each field, collection, cache and resource the change lets two threads reach, with the
   lock, immutability or confinement guarding it. A thread-safety claim in a doc comment or the PR
   body holds only by a concurrent test that fails with the guard removed.
2. List each lock the change adds, `git diff "$b"...HEAD | grep -nE '^\+.*([Ss]ynchronized|withLock|\.lock\(\))'`,
   and for each the code it holds the lock across: a blocking call, a callback or a second lock
   inside it is a deadlock or a pinned carrier thread to probe.
3. Interrupt each blocking call the change adds or alters while it waits, and read that the flag is
   restored and an `InterruptedIOException` thrown, or the interrupt added as suppressed
   (`CLAUDE.md`, Conventions).
4. Cancel each asynchronous call from the caller's side (the returned future, a `Mono` or `Flux`, a
   coroutine, a Netty `Future`) and from the native client's, at each stage it can be in: queued,
   sending, waiting for headers, streaming a body. The other side stops, its body and connection are
   released, and the call completes exactly once.
5. Race each check-then-act, close and completion the change writes against its neighbour: a close
   during a read, two completions of one future, a callback after cancel, a retry's wait against a
   cancel. Read each order the change relies on (steps by `Stage`, SSE events, pages, listeners) in
   both orders where two can arrive together.
6. Follow what a thread-local or the logging MDC carries across each thread hop the change adds.

The matrix is each shared state, lock, blocking call and asynchronous boundary, with the
interleaving, interrupt or cancellation run on it and both trees' results.
