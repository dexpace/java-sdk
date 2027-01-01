# I/O Module — Pluggable Stream Contracts

This document covers the design of the `org.dexpace.sdk.core.io` package: a small set of
interface contracts in `sdk-core`, a built-in JDK implementation used by default, and an
`IoProvider` seam that lets consumers swap in another streams library. An optional Okio 3.x
adapter ships in `sdk-io-okio3` (`Io.installProvider(OkioIoProvider)`); additional adapters can
be added by implementing one interface and verified against `IoProviderContract` in
`sdk-plugin-testing`.

## Table of Contents

- [Why This Shape](#why-this-shape)
- [Contracts](#contracts)
    - [Source / Sink](#source--sink)
    - [BufferedSource / BufferedSink](#bufferedsource--bufferedsink)
    - [Buffer](#buffer)
    - [IoProvider](#ioprovider)
    - [Io](#io)
- [Replayability](#replayability)
- [FileRequestBody and transports](#filerequestbody-and-transports)
- [MAX_BYTE_ARRAY_SIZE](#max_byte_array_size)
- [Lifecycle Integration](#lifecycle-integration)
- [Body Logging](#body-logging)
- [Writing an Adapter](#writing-an-adapter)
- [Performance](#performance)
- [Design Decisions](#design-decisions)

---

## Why This Shape

The SDK separates its stream contracts from any third-party I/O dependency for three reasons:

1. **Keep `sdk-core` free of third-party I/O dependencies.** `sdk-core` ships an internal
   JDK-backed `IoProvider` (`JdkIoProvider`) so callers need no extra I/O module out of the box
   and take on zero extra runtime dependencies.
2. **Let consumers opt into another I/O library.** Consumers that already depend on Okio 3.x
   can add `sdk-io-okio3` and install `OkioIoProvider` once at startup via
   `Io.installProvider(OkioIoProvider)`.
3. **Keep contracts small.** HTTP needs byte arrays, UTF-8/charset strings, peek, and `java.io`
   bridges. It does not need varints, hex, or binary numerics. The contract reflects what
   the HTTP layer actually calls.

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
    fun isExhausted(): Boolean
    fun readByte(): Byte
    fun readByteArray(): ByteArray
    fun readByteArray(byteCount: Long): ByteArray
    fun readUtf8(): String
    fun readUtf8(byteCount: Long): String
    fun readString(charset: Charset): String
    fun peek(): BufferedSource
    fun inputStream(): InputStream
    fun skip(byteCount: Long)
}

interface BufferedSink : Sink {
    fun write(source: ByteArray): BufferedSink
    fun write(source: ByteArray, offset: Int, byteCount: Int): BufferedSink
    fun writeAll(source: Source): Long
    fun writeUtf8(string: String): BufferedSink
    fun writeUtf8(string: String, beginIndex: Int, endIndex: Int): BufferedSink
    fun writeString(string: String, charset: Charset): BufferedSink
    fun outputStream(): OutputStream
}
```

The surface is intentionally small — fluent chains return `BufferedSink`, and typed fixed-length
reads (`readByte`, `readByteArray(byteCount)`, `readUtf8(byteCount)`, `skip`) throw
`EOFException` on premature EOF. `peek()` returns an independent non-consuming view over the
remaining source so logging and inspection can read bytes without advancing the primary cursor.
Callers needing line-by-line reading wrap `inputStream()` in a `BufferedReader`.

### Buffer

The canonical in-memory queue — both a source and a sink, with snapshot for logging.

```kotlin
interface Buffer : BufferedSource, BufferedSink {
    val size: Long
    fun snapshot(): ByteArray            // immutable copy
    fun clear()
    fun copyTo(out: Buffer, offset: Long = 0, byteCount: Long = size - offset): Buffer
}
```

Buffers are cheap; the adapter decides how to segment or pool internally. Calling
`IoProvider.buffer()` always returns a fresh instance from the adapter's perspective.

### IoProvider

The single factory seam between `sdk-core` and a concrete I/O implementation.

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

One interface, built-in default in `sdk-core`, optional explicit override, no classpath discovery
magic.

### Io

```kotlin
object Io {
    val provider: IoProvider                          // installed provider, or built-in JDK provider; never throws
    fun installProvider(provider: IoProvider)
}
```

By default, `Io.provider` returns `sdk-core`'s built-in JDK provider (`JdkIoProvider`) and never
throws. Applications that want another provider (such as `OkioIoProvider` from `sdk-io-okio3`)
install it explicitly once at startup via `Io.installProvider(OkioIoProvider)`. Installing a
provider still succeeds even if `Io.provider` was already read with the built-in default (`IO-33`).

`installProvider` is idempotent for the same instance: re-installing the provider that is
already installed is a no-op, while installing a *different* provider over an already-installed
one throws `IllegalStateException` rather than silently overwriting. For scoped overrides — the
test pattern of swapping in a fake for the duration of a block — use
`org.dexpace.sdk.core.testing.withIoProvider`, shipped in `sdk-plugin-testing`. It saves the
current provider, installs the fake, runs the block, and restores the original even on exception,
all over the same `@InternalDexpaceApi` swap seam (`Io.swapProvider`).

## Replayability

`RequestBody` exposes `isReplayable()` and the final method `toReplayable(maxBytes: Long)`. The
pipeline's retry, redirect, and auth-replay slots check `isReplayable()` and never buffer a
single-use body automatically; callers that may need to resend a single-use body call
`toReplayable(maxBytes)` before sending to get a replayable in-memory copy bounded by `maxBytes`
(throwing `BodyTooLargeException` if the declared length or streamed byte count exceeds
`maxBytes`).

Built-in bodies and their replayability:

| Factory                                      | `isReplayable()` | Replay strategy                                                                  |
|----------------------------------------------|------------------|----------------------------------------------------------------------------------|
| `RequestBody.create(bytes: ByteArray, …)`    | true             | Reuses the same array                                                            |
| `RequestBody.create(content: String, …)`     | true             | Strictly encodes once using `mediaType`'s charset (UTF-8 default), reuses bytes  |
| `RequestBody.form(fields: QueryParams)`      | true             | Pre-encodes the `application/x-www-form-urlencoded` payload in insertion order   |
| `RequestBody.encoded(serde, value, type, …)` | true             | Encodes eagerly through `serde` into a byte array                                |
| `RequestBody.create(file: Path, …)` / `FileRequestBody` | true  | Re-reads the file per write, in chunks of at most 64 KiB                         |
| `RequestBody.create(input: InputStream, contentLength, …)` | false | Always single-use (ignores `markSupported()`); `toReplayable(maxBytes)` buffers  |

`toReplayable(maxBytes)` on an already-replayable body short-circuits to `return this`, so the
cost of calling it on a byte-array, string, form, encoded, or file body is zero. For a
single-use body, it drains `writeTo` once through a capping sink into `Io.provider.buffer()`
and returns a byte-array-backed body.

After `toReplayable(maxBytes)` runs on a non-replayable body, **the original body is consumed** —
its underlying stream has been drained. Continue with the returned value.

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
`Response.buffer(maxBytes)`, `Response.peek(maxBytes)`, and `RequestBody.toReplayable(maxBytes)`
enforce bounds within `0..Buffer.MAX_BYTE_ARRAY_SIZE`.

## Lifecycle Integration

**Request side.** `RequestBody.writeTo(sink: BufferedSink)` is the integration point.
Body implementations call typed write methods (`writeUtf8`, `write(byteArray)`, `writeAll`)
on the sink — they never touch the provider directly. The transport layer constructs the
sink via `Io.provider.sink(outputStream)` and passes it in. `RequestBody.form(QueryParams)`
percent-encodes the payload into a byte array once at construction, so the resulting body is
replayable and needs no provider lookup at send time. `TransferProgress` wraps a `RequestBody`
or `ResponseBody` with a `ProgressListener` to observe uploaded and downloaded byte counts.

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
6. Verify conformance by subclassing `IoProviderContract` from `sdk-plugin-testing`, and document
   `Io.installProvider(YourProvider)` in your README.

`sdk-io-okio3` is the reference adapter implementation — see `OkioIoProvider.kt` and the
`internal/` package next to it.

## Performance

The contract is shaped so providers can implement the hot paths with **no per-call byte
copies** when both sides of an operation use the same provider (both the built-in segmented
`JdkIoProvider` and the optional `sdk-io-okio3` provider do):

- **`BufferedSink.write(source: Buffer, byteCount: Long)`** — segment ownership transfer.
  Bytes leave the source buffer and enter the sink buffer in O(segments), not O(bytes).
- **`Buffer.copyTo(out: Buffer, offset, byteCount)`** — segment copy/share without allocating
  a flat intermediate array across the whole buffer.
- **`BufferedSink.writeAll(source: Source)`** — drains directly in a segmented loop (and in
  `sdk-io-okio3`, delegates directly to `okio.BufferedSink.writeAll(okio.Source)` when both
  sides are Okio-backed).
- **`BufferedSource.peek()`** — non-consuming view over the underlying buffered segments.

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
- `RequestBody.form(QueryParams)` percent-encodes the payload into a byte array at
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
  foreign provider.
- Same for `Sink.write(source: Buffer, byteCount)` — fast path when source is your buffer.
- Cache adapter wrappers across calls when bridging foreign primitives — Okio reuses the
  same buffer reference across a buffered consumer's lifetime, so the wrapper allocation
  amortizes to zero (see `SdkSourceAdapter` in `sdk-io-okio3`).
- Mark every adapter class `internal`. The only public type should be your
  `IoProvider` singleton.

[TeeSink]: ../sdk-core/src/main/kotlin/org/dexpace/sdk/core/io/TeeSink.kt

## Design Decisions

### Built-in default provider with explicit opt-in override

Earlier versions relied on classpath discovery, which required consumers to add an extra I/O
adapter module and could fail under shaded jars, custom classloaders, or conflicting classpath
entries. `sdk-core` now ships an internal JDK-backed `IoProvider` (`JdkIoProvider`) as the
default so the SDK works out of the box with no bootstrap call. Applications that want another
implementation (such as `OkioIoProvider`) install it explicitly with `Io.installProvider(...)`.
Tests use `withIoProvider(...)` from `sdk-plugin-testing` for scoped overrides.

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

### No public internal staging `buffer` property

`BufferedSource` and `BufferedSink` intentionally omit a public `buffer` accessor. Exposing an
adapter's internal staging buffer invites callers to mutate internal state out of band, while
same-provider fast paths (`writeAll`, `copyTo`, `read`) can inspect their own internal types
directly without enlarging the public contract.
