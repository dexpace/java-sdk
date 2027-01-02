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
2. List each lock and monitor the change adds, a comment line and a `PUBLICATION` or `NONE` lazy
   left out:
   `git diff "$b"...HEAD -- '*.kt' '*.kts' | grep -nE '^\+.*([^[:alnum:]_]lazy([^[:alnum:]_]|$)|[Ss]ynchronized|withLock|\.(lock|tryLock|lockInterruptibly)\(|\.(read|write) *\{)' | grep -vE 'LazyThreadSafetyMode\.(PUBLICATION|NONE)|^[0-9]+:\+[[:space:]]*(//|/?\*)'`.
   A `synchronized` block, `@Synchronized` and a `lazy` in its default or `SYNCHRONIZED` mode or on
   a lock object each take a monitor, which pins a virtual thread's carrier where `CLAUDE.md` asks
   for a `ReentrantLock` (#478 cleared the default-mode ones found at `941cb74`). For each, read the code it
   holds the lock across: a blocking call, a callback or a second lock inside it is a deadlock or a
   pinned carrier to probe.
3. Interrupt each blocking call the change adds or alters while it waits, and read that the flag is
   restored and an `InterruptedIOException` thrown, or the interrupt added as suppressed
   (`CLAUDE.md`, Conventions); that the failure is classified non-retryable, so no retry re-issues
   it; and that each loop bounded by user input (retry attempts, pages, SSE events, drain loops)
   checks `Thread.currentThread().isInterrupted` at the top of each iteration
   (`docs/architecture.md`, "Cancellation").
4. Cancel each asynchronous call from the caller's side (the returned future, a `Mono` or `Flux`, a
   coroutine, a Netty `Future`) and from the native client's, at each stage it can be in: queued,
   sending, waiting for headers, streaming a body. The other side stops, its body and connection are
   released, and the call completes exactly once.
5. Race each check-then-act, close and completion the change writes against its neighbour: a close
   during a read, two completions of one future, a callback after cancel, a retry's wait against a
   cancel. Read each order the change relies on (hooks and interceptors by `Position` and `Order`,
   SSE events, pages, listeners) in both orders where two can arrive together.
6. Follow what a thread-local or the logging MDC carries across each thread hop the change adds.

The matrix is each shared state, lock, blocking call and asynchronous boundary, with the
interleaving, interrupt or cancellation run on it and both trees' results.
