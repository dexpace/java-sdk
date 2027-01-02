/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline.plugins

import org.dexpace.sdk.core.http.common.MediaType
import java.nio.charset.Charset
import java.util.concurrent.ConcurrentHashMap

/**
 * Renders captured request or response body preview bytes into a log-safe string (OBS-38).
 *
 * - Decodes text with the charset declared on [MediaType], falling back to UTF-8 when absent or
 *   unrecognized; malformed or truncated byte sequences yield replacement characters without
 *   throwing.
 * - Summarizes binary payloads as `[binary N bytes captured]` rather than emitting replacement-
 *   character noise, while respecting explicit fixed-width multi-byte charsets (UTF-16/UTF-32)
 *   whose ASCII encoding contains NUL bytes.
 */
internal object BodyPreviewFormat {
    private val defaultCharset: Charset = Charsets.UTF_8

    private const val SNIFF_SAMPLE_BYTES: Int = 1024
    private const val MAX_CONTROL_BYTE_RATIO: Double = 0.30
    private const val UNSIGNED_BYTE_MASK: Int = 0xFF
    private const val NUL: Int = 0x00
    private const val FIRST_PRINTABLE: Int = 0x20
    private const val TAB: Int = 0x09
    private const val LINE_FEED: Int = 0x0A
    private const val CARRIAGE_RETURN: Int = 0x0D
    private const val DEL: Int = 0x7F

    private val asciiWithNulByCharset: ConcurrentHashMap<Charset, Boolean> = ConcurrentHashMap()

    @JvmSynthetic
    internal fun render(
        bytes: ByteArray,
        mediaType: MediaType?,
    ): String {
        if (bytes.isEmpty()) {
            return ""
        }
        val declared = mediaType?.charset
        if (declared != null && encodesAsciiWithNul(declared)) {
            return String(bytes, declared)
        }
        if (!isLikelyText(bytes)) {
            return "[binary ${bytes.size} bytes captured]"
        }
        return String(bytes, declared ?: defaultCharset)
    }

    @JvmSynthetic
    internal fun isLikelyText(bytes: ByteArray): Boolean {
        if (bytes.isEmpty()) {
            return true
        }
        val sample = minOf(bytes.size, SNIFF_SAMPLE_BYTES)
        var controlBytes = 0
        for (i in 0 until sample) {
            val b = bytes[i].toInt() and UNSIGNED_BYTE_MASK
            if (b == NUL) {
                return false
            }
            if (isControlByte(b)) {
                controlBytes += 1
            }
        }
        return controlBytes.toDouble() / sample <= MAX_CONTROL_BYTE_RATIO
    }

    private fun encodesAsciiWithNul(charset: Charset): Boolean =
        asciiWithNulByCharset.computeIfAbsent(charset) { computeEncodesAsciiWithNul(it) }

    private fun computeEncodesAsciiWithNul(charset: Charset): Boolean =
        try {
            "A".toByteArray(charset).any { it.toInt() == NUL }
        } catch (_: Exception) {
            false
        }

    private fun isControlByte(b: Int): Boolean =
        (b < FIRST_PRINTABLE && b != TAB && b != LINE_FEED && b != CARRIAGE_RETURN) || b == DEL
}
