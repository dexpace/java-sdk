# HTTP Body Logging and Concurrency

This document covers the design of the SDK's HTTP body abstractions, the body logging system,
and the concurrency decisions behind them.

## Table of Contents

- [Overview](#overview)
- [HTTP Body Abstractions](#http-body-abstractions)
    - [RequestBody](#requestbody)
    - [ResponseBody](#responsebody)
    - [The I/O Seam](#the-io-seam)
- [Body Logging System](#body-logging-system)
    - [Architecture](#architecture)
    - [Request Logging — Preview Replayable Bodies, Tee Single-Use Bodies](#request-logging--preview-replayable-bodies-tee-single-use-bodies)
    - [Response Logging — Observe Reads, Opt-In Read-Ahead](#response-logging--observe-reads-opt-in-read-ahead)
    - [Logged body size vs. the body the consumer receives](#logged-body-size-vs-the-body-the-consumer-receives)
    - [Repeatable Copies and Opt-In Prefix Peeks](#repeatable-copies-and-opt-in-prefix-peeks)
- [Internal Stream Utilities](#internal-stream-utilities)
- [Concurrency Design](#concurrency-design)
    - [Why ReentrantLock Over synchronized](#why-reentrantlock-over-synchronized)
    - [Lock Scope in ObservedResponseBody](#lock-scope-in-observedresponsebody)
    - [Per-Concurrency-Model Guidance](#per-concurrency-model-guidance)
    - [Why Not Coroutine Mutex or Reactive Operators](#why-not-coroutine-mutex-or-reactive-operators)
- [Edge Cases and Safety](#edge-cases-and-safety)
- [Usage Examples](#usage-examples)

---

## Overview

The SDK's HTTP bodies are built on its own Okio-inspired I/O abstraction rather than directly
on `java.io`. `sdk-core` defines the interfaces — `Source`/`Sink`, `BufferedSource`/`BufferedSink`,
`Buffer`, `TeeSink` — and carries zero runtime dependencies; a concrete implementation plugs in
through a single `IoProvider` seam. The reference provider is `OkioIoProvider` in `sdk-io-okio3`,
backed by Okio 3.x. Because `sdk-core` codes against the abstraction, the body layer keeps the
**JDK 8+** target while staying safe to use from platform threads, virtual threads (Project
Loom), Kotlin coroutines, and reactive streams.

The `Logging` plugin (`org.dexpace.sdk.core.http.pipeline.plugins.Logging`) captures bounded
body previews for diagnostics under `HttpLogLevel.BODY_AND_HEADERS` without consuming the
underlying stream or blocking callers on eager drains.

### Key source files

| File                        | Package                | Visibility | Purpose                                                                 |
|-----------------------------|------------------------|------------|-------------------------------------------------------------------------|
| `RequestBody.kt`            | `http.request`         | public     | Abstract request body with factory methods (`writeTo(BufferedSink)`)    |
| `ResponseBody.kt`           | `http.response`        | public     | Abstract response body exposing `source(): BufferedSource`              |
| `ResponseExtensions.kt`     | `http.response`        | public     | `Response.buffer(maxBytes)` and `Response.peek(maxBytes)` helpers     |
| `ObservedRequestBody.kt`    | `http.request`         | internal   | Tee-write wrapper used only for non-replayable request bodies (`BODY-41`) |
| `ObservedResponseBody.kt`   | `http.pipeline.plugins`| internal   | Record-as-read wrapper emitting `http.response.body` once (`BODY-38`)   |
| `RequestBodyPreview.kt`     | `http.pipeline.plugins`| internal   | Bounded preview capture for replayable bodies vs. teeing single-use ones |
| `LoggingStage.kt`           | `http.pipeline.plugins`| internal   | `Logging` plugin slot stage (`http.request`, `http.response`, `http.response.body`) |
| `BoundedPreviewBuffer.kt`   | `internal`             | internal   | Growable, cap-bounded `ByteArray` preview accumulator (`BODY-17`, `BODY-38`) |
| `TeeSink.kt`                | `io`                   | internal   | `BufferedSink` that mirrors writes up to `tapLimit` into a `Buffer` or `TeeSink.Tap` |
| `io/*.kt`                   | `io`                   | public     | Buffer-centric memory stream interfaces (see [I/O Module](io.md))       |

---

## HTTP Body Abstractions

### RequestBody

`RequestBody` is an abstract class with a single core method:

```kotlin
abstract fun writeTo(sink: BufferedSink)
```

**Design decision: `BufferedSink` over a raw `OutputStream`.**

The `writeTo` contract pushes bytes to a `BufferedSink` provided by the transport. The sink is
one of the SDK's own I/O interfaces, so typed writes (`writeUtf8`, `writeString`, `write(ByteArray)`,
`writeAll(source)`) and buffer-to-buffer segment moves are available without forcing every body
to think in terms of a byte-at-a-time stream. Transports translate the sink to their native
output once, at the boundary.

Factory methods cover the common body shapes:

| Factory                                 | Replayable  | Backing                                                                                                      |
|-----------------------------------------|-------------|--------------------------------------------------------------------------------------------------------------|
| `create(source: BufferedSource, …)`     | No (single-use) | `BufferedSource` drained and closed by `writeTo`                                                         |
| `create(buffer: Buffer, …)`             | Yes         | In-memory `Buffer`, read via non-consuming `peek()`                                                          |
| `create(bytes: ByteArray, …)`           | Yes         | `ByteArray` written directly                                                                                 |
| `create(content: String, …)`            | Yes         | Encoded to a `ByteArray` at construction                                                                     |
| `create(input: InputStream, length, …)` | Conditional | Replayable when the stream supports `mark/reset` and `length` fits in a mark `readLimit`; otherwise single-use |
| `create(file: Path, …)`                 | Yes         | `FileRequestBody`; transports stream directly from disk without buffering the whole payload in memory        |
| `create(value: Any, serde: Serde, …)`   | Yes         | Serialized eagerly to a `ByteArray` through `serde.serializer`                                               |
| `create(formData: Map, …)`              | Yes         | URL-encoded once, delegates to the `ByteArray` shape                                                         |

Single-use bodies (`BufferedSource`-backed, non-resettable `InputStream`-backed) guard against
a second `writeTo` with an `AtomicBoolean` and throw `IllegalStateException` rather than silently
emitting zero bytes. `isReplayable()` reports whether `writeTo` is safe to call again, and
`toReplayable(provider)` drains a single-use body once into an in-memory `Buffer` and returns a
buffer-backed replayable equivalent — call it **before** `writeTo` when retries may be needed.

### ResponseBody

`ResponseBody` is an abstract `Closeable` class with a single read entry point:

```kotlin
abstract fun source(): BufferedSource
```

**Design decision: `BufferedSource` over a raw `InputStream`.**

The response body exposes a `BufferedSource` for efficient reads. A `BufferedSource` can be
adapted to a `java.io.InputStream` (`source().inputStream()`) when a caller needs the JDK type,
so nothing is lost by speaking the SDK's I/O abstraction at the contract.

**Single-use contract**: `source()` returns the same source instance, and once consumed the
bytes are gone. The body **must be closed** after use to release the underlying connection —
prefer `use {}`. When you need a repeatable in-memory copy, call `response.buffer(maxBytes)`;
when you only need a bounded prefix ahead of reading the live tail, call `response.peek(maxBytes)`.

### The I/O Seam

Both bodies are written against `sdk-core`'s I/O interfaces, never a concrete implementation.
`Io.provider` resolves the single `IoProvider` seam: an explicit `Io.installProvider(provider)`
always wins; otherwise `ServiceLoader` auto-discovers a single provider on the classpath (such as
`OkioIoProvider` from `sdk-io-okio3`). Zero or multiple discoverable providers with no explicit
install throw `IllegalStateException` with an actionable message. Tests use the test-fixtures
helper `org.dexpace.sdk.core.testing.withIoProvider` for scoped overrides. See the
[I/O Module](io.md) document for the segment model behind `Buffer`.

---

## Body Logging System

### Architecture

Under `HttpLogLevel.BODY_AND_HEADERS`, the `Logging` plugin provides **non-destructive
observation** of HTTP body content without buffering entire payloads or reading ahead by
default (`BODY-38`, `BODY-41`, `OBS-36`):

- **Request side (`BODY-41`)**: replayable bodies are previewed through a separate bounded
  read/write and passed to the transport **unwrapped**. Only non-replayable bodies are wrapped
  in the internal `ObservedRequestBody`, which tees bytes as they stream to the transport
  (`BODY-17`).
- **Response side (`BODY-38`)**: by default, the response body is wrapped in the internal
  `ObservedResponseBody`, which records up to `bodyPreviewMaxBytes` (default 8 KiB) **as the
  caller reads** and emits one `http.response.body` event on EOF, read error, or close — whichever
  comes first. Eager read-ahead is strictly opt-in via `Logging.Builder.enableReadAheadPreview(true)`
  and runs only via `Response.peek(maxBytes)` for known-length, non-SSE responses at or below
  `bodyPreviewMaxBytes`.

Side calls (for example, token refreshes issued by `Auth` through `Call.detachedSideSender`) are capped
at `HttpLogLevel.HEADERS`, so side requests never log bodies.

### Request Logging — Preview Replayable Bodies, Tee Single-Use Bodies

`RequestBodyPreview.kt` splits request logging by `body.isReplayable()`:

1. **Replayable body (`BODY-41`)**: `Logging` captures a bounded preview separately and hands
   the original `RequestBody` straight to the transport:
   - `FileRequestBody` is sampled directly via `FileChannel.read` into a `ByteArray` capped at
     `bodyPreviewMaxBytes`, never touching the transport sink.
   - Other replayable bodies write through a bounded `BoundedPreviewSink` that retains up to
     `bodyPreviewMaxBytes` and then ends the write by throwing, so a large body is not produced
     whole a second time. The write runs in a blocking region of the call, so a cancel interrupts it.
   - Because the outgoing `Request` is **unwrapped**, transports still see `FileRequestBody`
     and can stream it directly from disk.
2. **Non-replayable body (`BODY-17`)**: `Logging` wraps the body in `internal class
   ObservedRequestBody`, which mirrors writes through a `TeeSink` (via `TeeSink.Tap`) into a
   `ReentrantLock`-guarded `BoundedPreviewBuffer` capped at `bodyPreviewMaxBytes`, switching to
   lock-free `AtomicLong` byte counting once full (`XCUT-11`):

```
delegate.writeTo(...)
      │
      ▼
   TeeSink
      │                    │
      ▼ primary            ▼ TeeSink.Tap (capped at tapLimit)
  Transport BufferedSink   BoundedPreviewBuffer (ReentrantLock + ByteArray;
  (full wire payload)      lock-free AtomicLong total once full)
                                │
                                ▼
                         snapshot(maxBytes) / snapshotWithTotal(maxBytes) → ByteArray
```

Each `writeTo` clears the tap and resets `totalBytesWritten`, so retries do not accumulate bytes
from earlier attempts. If the delegate's `writeTo` throws partway, `snapshot(maxBytes)` returns
the bytes mirrored up to the failure point. If a transport calls `toReplayable()` on a wrapped
single-use body before writing, the returned `ObservedRequestBody` shares the same internal
`CaptureState` so the original wrapper still reports the captured preview and total byte count.

Request body fields (`request.body.size`, `request.body.preview`, `request.body.truncated`) are
attached to the `http.response` event (or failure `http.response` event) once the exchange
finishes. The size of a clipped replayable body is its `contentLength()`, `-1` when it declares none.

### Response Logging — Observe Reads, Opt-In Read-Ahead

**Problem**: Log response body content without consuming the stream, without buffering an
arbitrarily large body in memory, and without stalling a streaming or slow producer when the
caller has not yet asked for bytes.

**Default behavior — record as read (`ObservedResponseBody`, `BODY-38`).**

`Logging` wraps the response body in `internal class ObservedResponseBody`. It performs **no
eager read** when headers arrive:

```
Caller reads response.body.source().read(...)
      │
      ▼
ObservedSource (wraps delegate.source())
      │
      ├──► returns exact bytes to caller immediately
      └──► copies up to remaining preview cap (bodyPreviewMaxBytes) + increments totalBytesRead

On first terminal event (EOF, read error, or close):
      └──► emits `http.response.body` exactly once (atomic guard)
           with response.body.size, response.body.preview, response.body.truncated
           (plus error.type and cause on read failure)
```

When `close()` runs before EOF — for instance when `Retry` or `Redirect` discards an
intermediate response, or a caller closes without reading — `ObservedResponseBody.close()` emits
the event (with whatever bytes were read, possibly 0) **before** closing the delegate body. Reaching
EOF releases the delegate too, but it is not a close by the caller: later reads still report the end
(`IO-1`).

**Why record as read instead of eagerly draining a bounded prefix?**

An eager drain on response arrival buffers bytes before the caller asks for them, blocks on slow
or streaming producers (including SSE), and forces the pipeline to pay I/O and allocation even
when a caller discards the body or only reads headers. Recording as read observes exactly the
bytes the caller pulls, never blocks header delivery, never buffers the whole body, and works
identically on sync, async, chunked, and streaming responses.

**Opt-in read-ahead (`Logging.Builder.enableReadAheadPreview(true)`).**

Callers who want a preview logged immediately even if the consumer never reads the body can opt
in to bounded read-ahead. `Logging` enables it **only** when all three conditions hold:

1. `Logging.Builder.enableReadAheadPreview(true)` is set (default is `false`).
2. `body.contentLength()` is known and `in 0L..bodyPreviewMaxBytes.toLong()`.
3. The response `MediaType` is not `text/event-stream`.

When eligible, `LoggingStage` peeks up to
`minOf(bodyPreviewMaxBytes.toLong() + 1L, Buffer.MAX_BYTE_ARRAY_SIZE.toLong())` bytes via
`raw.peek(...)` and clips the logged preview to `bodyPreviewMaxBytes` so an under-reported
`contentLength()` still sets `truncated = true` (`OBS-36`). It emits the `http.response.body`
event immediately after `http.response`, and returns the `PeekedResponse`'s response whose body
replays the peeked prefix and then continues from the live delegate tail. `Response.peek` closes
the original response if reading the prefix fails.

### Logged body size vs. the body the consumer receives

Under `HttpLogLevel.BODY_AND_HEADERS`, `LoggingStage` logs two events for a normal response:

- `http.response` — emitted when response headers arrive; carries `response.content.length`
  (`response.body?.contentLength() ?: -1L`) and any captured request body fields.
- `http.response.body` — emitted once when the response body reaches EOF, fails, or closes (or
  immediately after `http.response` when opt-in read-ahead ran).

Each record's message is one line naming the method and the redacted URL (`OBS-39`). The rest is in
key-value fields:

| Field                     | Source                                    | What it reports                                                              |
|---------------------------|-------------------------------------------|------------------------------------------------------------------------------|
| `response.body.size`      | `observation.totalBytes`                  | Total bytes read from the response body (or peeked under read-ahead)         |
| `response.body.preview`   | `observation.preview`, formatted for logs | Bounded preview text/representation, capped at `bodyPreviewMaxBytes` (8 KiB) |
| `response.body.truncated` | `observation.truncated`                   | `true` when more bytes were read than fit in `response.body.preview`         |
| `response.content.length` | `response.body?.contentLength() ?: -1L`   | Declared `Content-Length` from the origin, or `-1` for unknown/streaming     |

Read `response.content.length` when you need the origin's declared wire length,
`response.body.size` for how many bytes were actually observed, and `response.body.truncated` to
tell whether `response.body.preview` was clipped.

### Repeatable Copies and Opt-In Prefix Peeks

When application code (not just logging) needs to read a response body more than once or inspect
a prefix before passing the response onward, use the public helpers in `ResponseExtensions.kt`:

- **`response.buffer(maxBytes: Long): Response`** — reads the entire body into memory up to
  `maxBytes`, closes the original response body, and returns a copy backed by an untracked,
  replayable in-memory `ResponseBody`. Fails with `IOException` if the body exceeds `maxBytes`
  (never silently truncates).
- **`response.peek(maxBytes: Long): PeekedResponse`** — reads up to `maxBytes` ahead into a
  `ByteArray` (`preview()`), leaving the remainder unread. `PeekedResponse.response` exposes a
  single-use body that replays the prefix and continues from the live delegate tail.

`maxBytes` must be in `0..(Int.MAX_VALUE - 8)` (`Buffer.MAX_BYTE_ARRAY_SIZE`). Buffers grow
incrementally with arriving bytes rather than pre-allocating to the declared `Content-Length`.

---

## Internal Stream Utilities

### TeeSink

`TeeSink` (package `org.dexpace.sdk.core.io`, `internal`) is a `BufferedSink` that mirrors writes
into a tap while forwarding the full payload to a primary sink (`IO-25`..`IO-29`). It supports a
`Buffer` tap and a `TeeSink.Tap` callback:

- **`Buffer` tap constructor (`IO-27`..`IO-29`)**: mirrors into a caller-supplied `Buffer`.
  String writes (`writeUtf8`, `writeString`) encode **once** into a lazily allocated, reused
  scratch buffer, copy non-destructively into the tap (`copyTo(tap)` — segment-share on Okio),
  and drain destructively into the primary (`primary.write(scratch, n)` — segment-move on Okio);
  whereas `write(ByteArray)` and `OutputStream` writes mirror directly into the tap and forward
  directly to `primary` without staging.
- **`TeeSink.Tap` constructor**: delivers mirrored slices to a callback using the same split
  (staged string writes, direct `write(ByteArray)` and `OutputStream` writes), used by
  `ObservedRequestBody` to copy up to `tapLimit` bytes into a `ReentrantLock`-guarded
  `BoundedPreviewBuffer` and then count remaining bytes lock-free with `AtomicLong`.

`TeeSink.close()`, `flush()`, and `emit()` forward to the primary sink only (`IO-29`), leaving
the tap intact for later snapshotting. Direct buffer access (`tee.buffer`) is unsupported and
throws (`IO-28`) — writing into the backing buffer would bypass mirroring or the primary sink
and silently corrupt the wire body.

`TeeSink` accepts a `tapLimit` (default `Long.MAX_VALUE`). Once reached, mirroring stops while
the **full** payload continues to the primary sink — the wire body is never truncated (`IO-26`).

---

## Concurrency Design

### Why ReentrantLock Over synchronized

`ObservedResponseBody` and `ObservedRequestBody` use `ReentrantLock` rather than `synchronized`
for virtual-thread compatibility:

| Aspect                  | `synchronized`                                    | `ReentrantLock`                                  |
|-------------------------|---------------------------------------------------|--------------------------------------------------|
| Platform threads        | Monitor lock                                      | `AbstractQueuedSynchronizer`                     |
| Virtual thread behavior | **Pins** the virtual thread to its carrier thread | Virtual thread **unmounts**, freeing the carrier |
| JDK availability        | JDK 1.0+                                          | JDK 5+ (within JDK 8 target)                     |
| Kotlin idiom            | `synchronized(lock) { }`                          | `lock.withLock { }`                              |

### Lock Scope in ObservedResponseBody

`ObservedResponseBody` uses two narrow `ReentrantLock`s (`sourceLock` and `previewLock`) and an
atomic `emitted` once-guard:

- **No lock is ever held across a delegate `read` or `close`.**
- `sourceLock` guards only lazy creation/caching of the wrapped `BufferedSource`.
- `previewLock` is held only while appending captured preview bytes into the bounded `ByteArray`
  or copying the preview snapshot when `onComplete` fires.
- `emitted.compareAndSet(false, true)` guarantees the `http.response.body` callback runs at most
  once across EOF, read errors, and concurrent `close()` calls.
- `closed.compareAndSet(false, true)` guarantees the delegate `ResponseBody` is closed at most
  once on every exit path.

`ObservedRequestBody` assumes a single concurrent writer (`writeTo`), while readers on other
threads (for example, the pipeline thread logging an early response while an async transport's
writer is still streaming) may call `snapshot`, `snapshotWithTotal`, and `totalBytesWritten`
concurrently (`XCUT-11`). Its `CaptureState` guards `BoundedPreviewBuffer` appends, resets, and
snapshots with a narrow `ReentrantLock` (never held across transport writes) and switches to a
lock-free `AtomicLong` byte counter once the preview cap is reached.

### Per-Concurrency-Model Guidance

`HttpPipeline` runs one engine for both `send` and `sendAsync`. Blocking body reads (`source()`)
always perform blocking I/O on the thread calling them; pick the dispatch model that matches
your runtime:

#### Platform threads

Call `pipeline.send(request)` (or `sendAsync(request, options, executor)` with a bounded pool).
`ObservedResponseBody` adds no lock contention across I/O reads.

#### Virtual threads (Project Loom, JDK 21+)

There is no separate virtual-threads adapter module. Pass a virtual-thread executor directly to
the pipeline builder (or to a specific `sendAsync` call):

```java
try (ExecutorService vt = Executors.newVirtualThreadPerTaskExecutor()) {
    HttpPipeline pipeline = HttpPipeline.builder(transport)
        .executor(vt)
        .build();
    CompletableFuture<Response> future = pipeline.sendAsync(request);
    // ...
}
```

Because `ObservedResponseBody` and `ObservedRequestBody` use `ReentrantLock` and never hold a lock
across blocking I/O, virtual threads unmount cleanly from their carrier threads during reads,
writes, and contention.

#### Kotlin coroutines (`sdk-async-coroutines`)

Use `Sender.sendAwait(request, options, executor)` (and `Sender.serverSentEvents(...)` for
streaming SSE as a `Flow`). Dispatch blocking body reads onto `Dispatchers.IO`:

```kotlin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.dexpace.sdk.async.coroutines.sendAwait

val response = pipeline.sendAwait(request)
val bodyText = withContext(Dispatchers.IO) {
    response.use { it.body?.source()?.readUtf8() }
}
```

#### Reactive streams (`sdk-async-reactor`)

Use `Sender.sendMono(request, options, executor)` (and `Sender.serverSentEvents(...)` or
`ServerSentEventReader.toFlux()` for SSE with backpressure). Move blocking body reads onto a
blocking-compatible scheduler:

```kotlin
import org.dexpace.sdk.async.reactor.sendMono
import reactor.core.publisher.Mono
import reactor.core.scheduler.Schedulers

pipeline.sendMono(request)
    .flatMap { response ->
        Mono.fromCallable { response.use { it.body?.source()?.readByteArray() } }
            .subscribeOn(Schedulers.boundedElastic())
    }
    .subscribe { bytes -> /* process */ }
```

#### Netty (`sdk-async-netty`)

Use `Sender.sendNettyFuture(request, eventLoop, options, executor)` to bridge calls onto a Netty
`EventExecutor` with bidirectional cancellation. Do not pass a Netty `EventExecutorGroup` as the
pipeline's blocking call executor — `Sender.sendAsync` rejects event-loop executors
synchronously with `IllegalStateException` so blocking work can never starve an event loop.

### Why Not Coroutine Mutex or Reactive Operators

`sdk-core` intentionally has zero runtime dependencies beyond the Kotlin standard library and
compile-only SLF4J API:

1. Adding `kotlinx-coroutines` or Reactor to `sdk-core` would force them on every consumer,
   including pure Java projects.
2. `suspend` functions on `ResponseBody` would break Java callers and the shared `Closeable`
   contract.

The core stays blocking-friendly and zero-dependency; coroutine, Reactor, and Netty ergonomics
live in `sdk-async-coroutines`, `sdk-async-reactor`, and `sdk-async-netty`.

---

## Edge Cases and Safety

| Edge Case                                | Handling                                                                               |
|------------------------------------------|----------------------------------------------------------------------------------------|
| Empty body                               | `http.response.body` logs `size = 0`, empty preview, `truncated = false`               |
| Null media type                          | Bytes are still observed; preview formatting handles missing charset safely            |
| Body larger than `bodyPreviewMaxBytes`   | Only the first `bodyPreviewMaxBytes` bytes are retained; `truncated = true`, full body still delivered |
| `close()` before reading                 | `http.response.body` emits once with `size = 0` before closing the delegate body       |
| Read failure mid-stream                  | Partial preview retained, `http.response.body` logs at `WARN` with `error.type` and cause, delegate closed once, error rethrown to caller |
| Double `close()`                         | Idempotent — `closed` atomic guard ensures delegate closes at most once                |
| Opt-in read-ahead on large or SSE body   | Skipped silently; falls back to record-as-read `ObservedResponseBody`                  |
| `RequestBody` is `FileRequestBody`       | Previewed via bounded `FileChannel.read`; sent unwrapped so transports see `FileRequestBody` |
| `writeTo()` on single-use `RequestBody`  | Source is consumed and closed; a second call throws `IllegalStateException`            |
| `writeTo()` on replayable `RequestBody`  | Sent unwrapped; safe to retry multiple times                                           |

---

## Usage Examples

### Enable body logging (record as read by default)

```kotlin
val pipeline = HttpPipeline.builder(transport)
    .install(
        Logging.builder()
            .level(HttpLogLevel.BODY_AND_HEADERS)
            .bodyPreviewMaxBytes(8 * 1024)
            .build(),
    )
    .build()

pipeline.send(request).use { response ->
    // `http.response.body` is emitted when EOF is reached or `response` closes.
    val text = response.body?.source()?.readUtf8()
}
```

### Opt in to bounded read-ahead preview for small known-length responses

```kotlin
val logging = Logging.builder()
    .level(HttpLogLevel.BODY_AND_HEADERS)
    .bodyPreviewMaxBytes(8 * 1024)
    .enableReadAheadPreview(true)   // default is false; ignored for unknown-length and SSE responses
    .build()
```

### Repeatable read or prefix peek in application code

```kotlin
// Repeatable in-memory copy (fails with IOException if body exceeds maxBytes)
val buffered = response.buffer(maxBytes = 1024 * 1024)
val first = buffered.body?.source()?.readUtf8()
val second = buffered.body?.source()?.readUtf8()

// Prefix peek without buffering the whole body
val peeked = response.peek(maxBytes = 4 * 1024)
val prefix = peeked.preview()
peeked.response.use { live ->
    val full = live.body?.source()?.readByteArray()   // replays prefix, then live tail
}
```
