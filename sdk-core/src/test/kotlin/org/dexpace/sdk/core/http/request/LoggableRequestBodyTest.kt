/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.request

import org.dexpace.sdk.core.http.common.MediaType
import org.dexpace.sdk.core.io.BufferedSink
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.io.OkioIoProvider
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Tests for the internal [LoggableRequestBody] (SD-63, BODY-17, BODY-18..21, #254, #341).
 *
 * Dispositions of the 8 `LoggableRequestBody` tests moved out of
 * `sdk-io-okio3`'s `OkioIoProviderTest` when `LoggableRequestBody` became `internal` (SD-63):
 * - `LoggableRequestBody captures bytes without disturbing primary write` -> moved here
 *   (`captures bytes without disturbing primary OutputStream write`)
 * - `LoggableRequestBody snapshot is empty before writeTo` -> covered by
 *   `snapshot before writeTo returns empty array`
 * - `LoggableRequestBody tee encodes once and primary receives identical bytes` -> moved here
 *   (`tee encodes once across multiple Okio segments and primary receives identical bytes`)
 * - `LoggableRequestBody bounded snapshot returns at most maxBytes` -> covered by
 *   `snapshot with maxBytes truncates to the requested prefix` and
 *   `bounded snapshot preserves full tap for later reads`
 * - `LoggableRequestBody snapshot reflects bytes written up to a writeTo failure` -> covered by
 *   `snapshot captures bytes written before a delegate failure`
 * - `LoggableRequestBody wraps single-use sources without double-consuming` -> moved here
 *   (`wraps single-use source without double-consuming`)
 * - `LoggableRequestBody wrapping a single-use body becomes replayable after toReplayable` ->
 *   moved here and strengthened for #254
 *   (`toReplayable shares capture state so writing replayable copy populates original snapshot`)
 * - `LoggableRequestBody snapshot maxBytes clamps to MAX_BYTE_ARRAY_SIZE` -> moved here
 *   (`snapshot maxBytes clamps to MAX_BYTE_ARRAY_SIZE`)
 */
class LoggableRequestBodyTest {
    @BeforeTest
    fun installProvider() {
        Io.installProvider(OkioIoProvider)
    }

    @Test
    fun `mediaType is delegated to the wrapped body`() {
        val type = MediaType.parse("text/plain")
        val delegate = RequestBody.create("x".toByteArray(), type)
        val wrapper = LoggableRequestBody(delegate)
        assertSame(type, wrapper.mediaType())
    }

    @Test
    fun `mediaType is null when delegate exposes no media type`() {
        val delegate = RequestBody.create("x".toByteArray())
        val wrapper = LoggableRequestBody(delegate)
        assertNull(wrapper.mediaType())
    }

    @Test
    fun `contentLength is delegated to the wrapped body`() {
        val delegate = RequestBody.create("hello".toByteArray())
        val wrapper = LoggableRequestBody(delegate)
        assertEquals(5L, wrapper.contentLength())
    }

    @Test
    fun `isReplayable returns true when delegate is replayable`() {
        val delegate = RequestBody.create("x".toByteArray())
        val wrapper = LoggableRequestBody(delegate)
        assertTrue(wrapper.isReplayable())
    }

    @Test
    fun `isReplayable returns false when delegate is single-use`() {
        val delegate = RequestBody.create(Io.provider.source("x".toByteArray()))
        val wrapper = LoggableRequestBody(delegate)
        assertFalse(wrapper.isReplayable())
    }

    @Test
    fun `writeTo mirrors bytes through to sink and tap`() {
        val payload = "payload".toByteArray()
        val delegate = RequestBody.create(payload)
        val wrapper = LoggableRequestBody(delegate)
        val sink = Io.provider.buffer()

        wrapper.writeTo(sink)

        assertContentEquals(payload, sink.snapshot())
        assertContentEquals(payload, wrapper.snapshot())
        assertEquals(payload.size.toLong(), wrapper.totalBytesWritten)
    }

    @Test
    fun `captures bytes without disturbing primary OutputStream write`() {
        val original = RequestBody.create(OkioIoProvider.source("payload-xyz".toByteArray()))
        val loggable = LoggableRequestBody(original)

        val out = ByteArrayOutputStream()
        val sink = OkioIoProvider.sink(out)
        loggable.writeTo(sink)
        sink.flush()

        assertContentEquals("payload-xyz".toByteArray(), out.toByteArray())
        assertContentEquals("payload-xyz".toByteArray(), loggable.snapshot())
    }

    @Test
    fun `tee encodes once across multiple Okio segments and primary receives identical bytes`() {
        val payload = "x".repeat(20_000)
        val original =
            object : RequestBody() {
                override fun mediaType(): MediaType? = null

                override fun writeTo(sink: BufferedSink) {
                    sink.writeUtf8(payload)
                    sink.write(payload.toByteArray())
                    sink.flush()
                }
            }
        val loggable = LoggableRequestBody(original)

        val out = ByteArrayOutputStream()
        val sink = OkioIoProvider.sink(out)
        loggable.writeTo(sink)
        sink.flush()

        val expected = (payload + payload).toByteArray()
        assertContentEquals(expected, out.toByteArray())
        assertContentEquals(expected, loggable.snapshot())
        assertEquals(expected.size.toLong(), loggable.totalBytesWritten)
    }

    @Test
    fun `wraps single-use source without double-consuming`() {
        val data = "single-use payload"
        val original = RequestBody.create(OkioIoProvider.source(data.toByteArray()))
        val loggable = LoggableRequestBody(original)

        val out = ByteArrayOutputStream()
        val sink = OkioIoProvider.sink(out)
        loggable.writeTo(sink)
        sink.flush()

        assertContentEquals(data.toByteArray(), out.toByteArray())
        assertContentEquals(data.toByteArray(), loggable.snapshot())
    }

    @Test
    fun `writeTo clears tap between attempts so repeated writes do not accumulate`() {
        val delegate = RequestBody.create("abc".toByteArray())
        val wrapper = LoggableRequestBody(delegate)

        wrapper.writeTo(Io.provider.buffer())
        wrapper.writeTo(Io.provider.buffer())

        assertContentEquals("abc".toByteArray(), wrapper.snapshot())
        assertEquals(3L, wrapper.totalBytesWritten)
    }

    @Test
    fun `snapshot before writeTo returns empty array`() {
        val wrapper = LoggableRequestBody(RequestBody.create("x".toByteArray()))
        assertContentEquals(ByteArray(0), wrapper.snapshot())
        assertEquals(0L, wrapper.totalBytesWritten)
    }

    @Test
    fun `snapshot with maxBytes truncates to the requested prefix`() {
        val delegate = RequestBody.create("0123456789".toByteArray())
        val wrapper = LoggableRequestBody(delegate)
        wrapper.writeTo(Io.provider.buffer())
        assertContentEquals("01234".toByteArray(), wrapper.snapshot(5))
    }

    @Test
    fun `bounded snapshot preserves full tap for later reads`() {
        val payload = "abcdefghij".repeat(100)
        val wrapper = LoggableRequestBody(RequestBody.create(OkioIoProvider.source(payload.toByteArray())))
        wrapper.writeTo(OkioIoProvider.sink(ByteArrayOutputStream()))

        val preview = wrapper.snapshot(64)
        assertEquals(64, preview.size)
        assertContentEquals(payload.toByteArray().copyOfRange(0, 64), preview)
        assertEquals(1000, wrapper.snapshot().size)
    }

    @Test
    fun `snapshot with maxBytes larger than payload returns full payload`() {
        val delegate = RequestBody.create("abc".toByteArray())
        val wrapper = LoggableRequestBody(delegate)
        wrapper.writeTo(Io.provider.buffer())
        assertContentEquals("abc".toByteArray(), wrapper.snapshot(99))
    }

    @Test
    fun `snapshot maxBytes clamps to MAX_BYTE_ARRAY_SIZE`() {
        val wrapper = LoggableRequestBody(RequestBody.create("tiny".toByteArray()))
        wrapper.writeTo(OkioIoProvider.sink(ByteArrayOutputStream()))
        assertContentEquals("tiny".toByteArray(), wrapper.snapshot(Int.MAX_VALUE))
    }

    @Test
    fun `snapshot with negative maxBytes throws`() {
        val wrapper = LoggableRequestBody(RequestBody.create("x".toByteArray()))
        assertFailsWith<IllegalArgumentException> { wrapper.snapshot(-1) }
    }

    @Test
    fun `toReplayable returns this when delegate is already replayable`() {
        val delegate = RequestBody.create("x".toByteArray())
        val wrapper = LoggableRequestBody(delegate)
        assertSame(wrapper, wrapper.toReplayable(Io.provider))
    }

    @Test
    fun `toReplayable shares capture state so writing replayable copy populates original snapshot`() {
        val delegate = RequestBody.create(Io.provider.source("logged-once".toByteArray()))
        val wrapper = LoggableRequestBody(delegate)
        assertFalse(wrapper.isReplayable())

        val replayable = wrapper.toReplayable(Io.provider)
        assertNotSame(wrapper, replayable)
        assertTrue(replayable.isReplayable())
        assertTrue(replayable is LoggableRequestBody)

        val sink1 = Io.provider.buffer()
        val sink2 = Io.provider.buffer()
        replayable.writeTo(sink1)
        replayable.writeTo(sink2)

        assertContentEquals("logged-once".toByteArray(), sink1.snapshot())
        assertContentEquals("logged-once".toByteArray(), sink2.snapshot())
        assertContentEquals("logged-once".toByteArray(), replayable.snapshot())
        // #254: original wrapper held by LoggingStage sees bytes written via toReplayable().
        assertContentEquals("logged-once".toByteArray(), wrapper.snapshot())
        assertEquals(11L, wrapper.totalBytesWritten)
    }

    @Test
    fun `bounded wrapper caps the tap but streams the full body to the sink`() {
        val payload = "0123456789".toByteArray()
        val delegate = RequestBody.create(payload)
        val wrapper = LoggableRequestBody.bounded(delegate, Io.provider, tapLimit = 4)
        val sink = Io.provider.buffer()

        wrapper.writeTo(sink)

        assertContentEquals(payload, sink.snapshot())
        assertContentEquals("0123".toByteArray(), wrapper.snapshot())
        assertEquals(10L, wrapper.totalBytesWritten)
    }

    @Test
    fun `bounded wrapper preserves the tap cap and shared capture across a replayable rewrite`() {
        val delegate = RequestBody.create(Io.provider.source("0123456789".toByteArray()))
        val wrapper = LoggableRequestBody.bounded(delegate, Io.provider, tapLimit = 3)
        val replayable = wrapper.toReplayable(Io.provider)
        assertTrue(replayable is LoggableRequestBody)

        val sink = Io.provider.buffer()
        replayable.writeTo(sink)

        assertContentEquals("0123456789".toByteArray(), sink.snapshot(), "full body must reach the sink")
        assertContentEquals("012".toByteArray(), replayable.snapshot(), "tap cap must survive the rewrite")
        assertContentEquals("012".toByteArray(), wrapper.snapshot(), "original wrapper must share capture")
        assertEquals(10L, wrapper.totalBytesWritten)
    }

    @Test
    fun `default wrapper mirrors the entire body unbounded`() {
        val payload = "x".repeat(20_000).toByteArray()
        val wrapper = LoggableRequestBody(RequestBody.create(payload))
        val sink = Io.provider.buffer()
        wrapper.writeTo(sink)
        assertContentEquals(payload, sink.snapshot())
        assertContentEquals(payload, wrapper.snapshot(), "default path mirrors the whole body")
    }

    @Test
    fun `snapshot captures bytes written before a delegate failure`() {
        val delegate =
            object : RequestBody() {
                override fun mediaType(): MediaType? = null

                override fun writeTo(sink: BufferedSink) {
                    sink.write("partial".toByteArray())
                    throw IOException("boom")
                }
            }
        val wrapper = LoggableRequestBody(delegate)
        val sink = Io.provider.buffer()
        assertFailsWith<IOException> { wrapper.writeTo(sink) }
        assertContentEquals("partial".toByteArray(), wrapper.snapshot())
    }
}
