# I/O Module — Pluggable Stream Contracts

This document covers the design of the `org.dexpace.sdk.core.io` package: a small set of
interface contracts in `sdk-core` plus an `IoProvider` seam that lets the SDK sit on top of
any streams library. The current implementation is `sdk-io-okio3` (Okio 3.x); additional
adapters (Okio 2, plain `java.io`, custom) can be added by implementing one interface.

## Table of Contents

- [Why This Shape](#why-this-shape)
- [Contracts](#contracts)
    - [Source / Sink](#source--sink)
    - [BufferedSource / BufferedSink](#bufferedsource--bufferedsink)
    - [Buffer](#buffer)
    - [IoProvider](#ioprovider)
    - [Io](#io)
- [Lifecycle Integration](#lifecycle-integration)
- [Body Logging](#body-logging)
- [Writing an Adapter](#writing-an-adapter)
- [Design Decisions](#design-decisions)

---

## Why This Shape

The SDK does not implement memory streams itself. Building a from-scratch segment pool gets
in the way of three goals:

1. **Keep `sdk-core` zero-dep.** A purpose-built segment pool means a lot of internal code
   that has to ship in every consumer's jar whether they want it or not.
2. **Let consumers pick the I/O lib.** Some consumers want Okio 3.x. Some are stuck on Okio
   2.x because of transitive constraints. Some want plain `java.io` for the smallest
   classpath. The SDK should not force this choice.
3. **Keep contracts small.** HTTP needs byte arrays, UTF-8 strings, lines, peek, and `java.io`
   bridges. It does not need varints, hex, or binary numerics. The contract reflects what
   the HTTP layer actually calls.

So `sdk-core/io/` ships **interfaces only**. The HTTP layer consumes the interfaces; an
adapter module (`sdk-io-okio3`) wires a real implementation in once at startup.

## Contracts

### Source / Sink

The primitive byte-channel layer. Adapters implement these; callers rarely interact
directly.

```kotlin
interface Source : Closeable {
    fun read(sink: Buffer, byteCount: Long): Long  // -1 on EOF
}

interface Sink : Closeable {
    fun write(source: Buffer, byteCount: Long)
    fun flush()
}
```

Both methods are `Buffer`-mediated — the only abstraction every adapter must implement.

### BufferedSource / BufferedSink

The HTTP-pragmatic typed surface. This is what request/response body code actually calls.

```kotlin
interface BufferedSource : Source {
    val buffer: Buffer
    fun isExhausted(): Boolean
    fun readByte(): Byte
    fun readByteArray(): ByteArray
    fun readByteArray(byteCount: Long): ByteArray
    fun readUtf8(): String
    fun readUtf8(byteCount: Long): String
    fun readUtf8Line(): String?
    fun readString(charset: Charset): String
    fun peek(): BufferedSource
    fun inputStream(): InputStream
    fun skip(byteCount: Long)
    fun slice(offset: Long, byteCount: Long): BufferedSource
}

interface BufferedSink : Sink {
    val buffer: Buffer
    fun write(source: ByteArray): BufferedSink
    fun write(source: ByteArray, offset: Int, byteCount: Int): BufferedSink
    fun writeAll(source: Source): Long
    fun writeUtf8(string: String): BufferedSink
    fun writeUtf8(string: String, beginIndex: Int, endIndex: Int): BufferedSink
    fun writeString(string: String, charset: Charset): BufferedSink
    fun outputStream(): OutputStream
    fun emit(): BufferedSink
}
```

The surface is intentionally small — fluent chains return `BufferedSink`, reads are
exception-on-EOF for typed forms (`readByte`, `readUtf8(byteCount)`) and null-on-EOF for
line reads, matching the Okio convention so adapters can pass through cheaply. `peek()` and
`slice(offset, byteCount)` both return non-consuming views — `peek()` over the whole
remaining source, `slice` over a length-bounded window — so logging and signing can read
the same bytes without advancing the primary cursor.

### Buffer

The canonical in-memory queue — both a source and a sink, with snapshot for logging.

```kotlin
interface Buffer : BufferedSource, BufferedSink {
    val size: Long
    fun snapshot(): ByteArray            // immutable copy
    fun clear()
    fun copyTo(out: Buffer, offset: Long = 0, byteCount: Long = size - offset): Buffer
    override val buffer: Buffer get() = this
}
```

Buffers are cheap; the adapter decides whether to pool internally. Calling
`IoProvider.buffer()` always returns a fresh instance from the adapter's perspective.

### IoProvider

The single factory seam between `sdk-core` and the adapter.

```kotlin
interface IoProvider {
    fun buffer(): Buffer
    fun source(input: InputStream): BufferedSource
    fun source(bytes: ByteArray): BufferedSource
    fun sink(output: OutputStream): BufferedSink
    fun bufferedSource(source: Source): BufferedSource
    fun bufferedSink(sink: Sink): BufferedSink
}
```

Replaces what was previously two `ServiceLoader`-backed companion factories. One interface,
explicit installation, no global magic.

### Io

```kotlin
object Io {
    val provider: IoProvider                          // explicit install, then ServiceLoader; throws if 0 or >1
    fun installProvider(provider: IoProvider)
}
```

An explicit `Io.installProvider(OkioIoProvider)` always wins. When no explicit provider has been
installed, `Io.provider` auto-discovers a single `IoProvider` on the classpath via
`ServiceLoader` (checking the thread-context classloader first), caches it process-wide, and
throws `IllegalStateException` with an actionable message when zero or multiple providers are
found.

`installProvider` is idempotent for the same instance: re-installing the provider that is
already installed is a no-op, while installing a *different* provider over an existing one
throws `IllegalStateException` rather than silently overwriting. For scoped overrides — the
test pattern of swapping in a fake for the duration of a block — use
`org.dexpace.sdk.core.testing.withIoProvider`, shipped in the `sdk-core` test-fixtures
artifact. It saves the current provider, installs the fake, runs the block, and restores
the original even on exception, all over the same `internal` swap seam.

## Replayability

`RequestBody` exposes `isReplayable()` and `toReplayable(provider)`. The pipeline's retry,
redirect, and auth-replay slots check `isReplayable()` and never buffer a single-use body
automatically; callers that may need to resend a single-use body call `toReplayable()` before
sending to get a body whose `writeTo` can be invoked any number of times producing identical bytes.

Built-in bodies and their replayability:

| Factory                                  | `isReplayable()` | Replay strategy                                                |
|------------------------------------------|------------------|----------------------------------------------------------------|
| `create(bytes: ByteArray, …)`            | true             | Reuses the same array                                          |
| `create(content: String, …)`             | true             | Encodes once, reuses the byte array                            |
| `create(formData: Map, …)`               | true             | Pre-encodes the form payload as bytes                          |
| `create(buffer: Buffer, …)`              | true             | Non-consuming `peek()` per write                               |
| `create(file: Path, …)` / `FileRequestBody` | true          | Re-reads the file per write, in chunks of at most 64 KiB       |
| `create(input: InputStream, length, …)` when `markSupported()` and `length <= MAX_BYTE_ARRAY_SIZE` | true | `mark()` at construction; `reset()` per write — zero memory copy |
| `create(input: InputStream, length, …)` otherwise | false   | Single-use; `toReplayable` drains into an in-memory buffer     |
| `create(source: BufferedSource, …)`      | false            | Single-use; `toReplayable` drains into an in-memory buffer     |

The default `toReplayable` on the base class drains `writeTo` once into `provider.buffer()`
and returns a buffer-backed body. Already-replayable bodies short-circuit to `return this`,
so the cost of calling `toReplayable` on a byte-array body is zero.

After `toReplayable` returns on a non-replayable body, **the original body is consumed** —
its underlying source has been drained. Continue with the returned value.

## FileRequestBody and transports

`FileRequestBody` is its own public type so a transport can recognize a file and send it its own
way. There is no `toByteBuffer()` method (deleted; SD-106). Neither built-in transport treats a file
specially or issues a kernel `sendfile(2)` syscall: OkHttp calls `writeTo` on the thread that sends,
and the JDK transport pipes a file over 64 KiB through a writer thread. `writeTo` copies the slice in
chunks of at most 64 KiB, so a large file is never held in memory whole, and throws an `IOException` when
the file ends early. It does not use `FileChannel.transferTo` into
`Channels.newChannel(sink.outputStream())`: interrupting the writing thread would then close the
transport's sink from the interrupting thread while it is still in use.

## MAX_BYTE_ARRAY_SIZE

`Buffer.MAX_BYTE_ARRAY_SIZE` (`Int.MAX_VALUE - 8`) is the JVM's effective single-byte-array
limit. `Buffer.snapshot()` throws `IllegalStateException` with an actionable message when
the buffer exceeds it; callers should stream via `inputStream()` or `copyTo(out)` instead.
`Response.buffer(maxBytes)` and `Response.peek(maxBytes)` enforce bounds within
`0..Buffer.MAX_BYTE_ARRAY_SIZE`.

## Lifecycle Integration

**Request side.** `RequestBody.writeTo(sink: BufferedSink)` is the integration point.
Body implementations call typed write methods (`writeUtf8`, `write(byteArray)`, `writeAll`)
on the sink — they never touch the provider directly. The transport layer constructs the
sink via `Io.provider.sink(outputStream)` and passes it in. The form-body factory
(`RequestBody.create(formData, charset)`) percent-encodes the payload into a byte array
once at construction, so the resulting body is replayable and needs no provider lookup at
send time.

**Response side.** `ResponseBody.source(): BufferedSource` is the integration point. The
transport layer wraps the response `InputStream` via `Io.provider.source(inputStream)`
and constructs a `ResponseBody.create(source, mediaType, contentLength)`. Callers read
typed values from the source.

## Body Logging

Under `HttpLogLevel.BODY_AND_HEADERS`, the `Logging` plugin uses two `internal` wrappers:

- **`ObservedRequestBody`** (in `http/request/`, `internal`) wraps only **non-replayable**
  request bodies with a `TeeSink` (via `TeeSink.Tap`) into a `ReentrantLock`-guarded
  `BoundedPreviewBuffer` capped at `bodyPreviewMaxBytes`, switching to lock-free `AtomicLong`
  byte counting once full so concurrent snapshot reads stay thread-safe (`BODY-17`, `XCUT-11`).
  Replayable bodies (including `FileRequestBody`) are previewed separately and sent unwrapped
  (`BODY-41`).

- **`ObservedResponseBody`** (in `http/pipeline/plugins/`, `internal`) wraps response bodies
  and records up to `bodyPreviewMaxBytes` **as the caller reads**, emitting `http.response.body`
  once on EOF, read error, or close (`BODY-38`). Opt-in read-ahead runs only via
  `Response.peek(maxBytes)` when `Logging.Builder.enableReadAheadPreview(true)` is enabled.

`TeeSink` lives in `io/` as an `internal` helper — an implementation detail of request logging.
See [HTTP Body Logging and Concurrency](http-body-logging-and-concurrency.md) for details.

## Writing an Adapter

To add a new I/O implementation:

1. Create a new Gradle module.
2. Depend on `:sdk-core` and your I/O library of choice.
3. Implement `IoProvider`. The whole surface is six methods.
4. Expose a single public type (recommended: a Kotlin `object` named `<Library>IoProvider`).
5. Mark every adapter class `internal` so callers see only the contracts.
6. Register the provider via `META-INF/services/org.dexpace.sdk.core.io.IoProvider` for
   `ServiceLoader` auto-discovery and document `Io.installProvider(YourProvider)` in your README.

`sdk-io-okio3` is the reference implementation — see `OkioIoProvider.kt` and the
`internal/` package next to it.

## Performance

The contract is shaped so adapters can implement the hot paths with **no per-call byte
copies** when both sides of an operation use the same adapter. With the bundled
`sdk-io-okio3` provider:

- **`BufferedSink.write(source: Buffer, byteCount: Long)`** — segment ownership transfer.
  Bytes leave the source buffer and enter the sink buffer in O(segments), not O(bytes).
- **`Buffer.copyTo(out: Buffer, offset, byteCount)`** — segment reference share. The
  destination buffer gains read access to the source's segments by ref-count increment.
- **`BufferedSink.writeAll(source: Source)`** — when the source is also Okio-backed,
  delegates directly to `okio.BufferedSink.writeAll(okio.Source)` which drains in a single
  segment-transferring loop.
- **`BufferedSource.peek()`** — non-consuming view backed by segment refs. Multiple previews of
  a buffered source cost O(viewers), not O(bytes × viewers).

The HTTP integration code is built to use these fast paths:

- `ObservedResponseBody` copies only up to the remaining preview cap from the caller's read
  buffer using `sink.copyTo(scratch, offset, toCapture)` and allocates no scratch buffer once
  the cap is reached.
- `ObservedRequestBody` (for non-replayable bodies) uses [`TeeSink`][TeeSink] with a
  `TeeSink.Tap` backed by a `ReentrantLock`-guarded `BoundedPreviewBuffer`. String writes
  (`writeUtf8`, `writeString`) encode **once** into a lazily allocated, reused scratch buffer,
  mirror up to the remaining `tapLimit` budget (segment-share `copyTo(tap)` for `Buffer` taps
  per `IO-27`..`IO-29`, or prefix copy into `BoundedPreviewBuffer`'s `ByteArray` for
  `TeeSink.Tap`), and drain the full staged chunk to `primary.write(scratch, n)` (segment-move);
  whereas `write(ByteArray)` and `OutputStream` writes mirror directly into the tap and forward
  directly to `primary` without staging. Once `tapLimit` is reached, mirroring stops and
  `ObservedRequestBody`'s tap bypasses the lock to update only an `AtomicLong` byte counter.
- `RequestBody.create(formData, …)` percent-encodes the payload into a byte array at
  construction, so the send path is a plain `write(bytes)` with no provider lookup at all.

### Bounded previews

Logging multi-MB bodies as a single `ByteArray` is wasteful when you only want a small preview.
`Logging` caps both request and response previews at `bodyPreviewMaxBytes` (default 8 KiB), and
`ObservedRequestBody.snapshot(maxBytes: Int)` (and `snapshotWithTotal(maxBytes: Int)`) copies
at most `maxBytes` from the `ReentrantLock`-guarded `BoundedPreviewBuffer` without mutating it.

### Adapter implementation guidance

If you're writing a new `IoProvider`:

- Implement `Source.read(sink: Buffer, byteCount)` with an `is`-check fast path for your
  own concrete `Buffer` type. Use a byte-array fallback only when the destination is a
  foreign adapter.
- Same for `Sink.write(source: Buffer, byteCount)` — fast path when source is your buffer.
- Cache adapter wrappers across calls when bridging foreign primitives — Okio reuses the
  same buffer reference across a buffered consumer's lifetime, so the wrapper allocation
  amortizes to zero (see `SdkSourceAdapter` in `sdk-io-okio3`).
- Mark every adapter class `internal`. The only public type should be your
  `IoProvider` singleton.

[TeeSink]: ../sdk-core/src/main/kotlin/org/dexpace/sdk/core/io/TeeSink.kt

## Design Decisions

### Explicit override with ServiceLoader fallback

Earlier versions relied on bare `ServiceLoader` discovery alone (silent failures and
non-deterministic `.first()` selection when multiple providers were present). `Io.provider` now
combines both: an explicit `Io.installProvider(...)` always wins, and when none is installed,
`ServiceLoader` resolves a single provider on the classpath and fails loudly with
`IllegalStateException` if zero or multiple providers are found. Tests use `withIoProvider(...)`
for scoped overrides.

### Single IoProvider over separate source/sink factories

The previous design split into `BufferedSourceFactory` and `BufferedSinkFactory`. A single
provider has lower binding overhead (one install call, one global), and an adapter can
share state across source and sink construction (a buffer pool, a thread-local arena).

### Drop NIO inheritance

The previous interfaces extended `ReadableByteChannel` / `WritableByteChannel` / `ByteChannel`.
Nothing in the SDK calls the `ByteBuffer` overloads — they were dead surface that every
adapter still had to stub. Dropping them makes adapter implementations smaller. An adapter
that wants NIO interop can implement `ReadableByteChannel` separately on its concrete
class.

### `val buffer: Buffer` on Buffered* interfaces

Every `BufferedSource` and `BufferedSink` exposes a `buffer` property. This is the
adapter's *internal* staging buffer — for `Buffer` it's `this`; for an Okio-backed source
it wraps `okio.BufferedSource.buffer`. The legitimate use is fast-path transfer in
`writeAll(source)` when both sides happen to be the same kind of adapter (avoids extra
copies). Mutating the returned buffer directly is undefined behavior.
