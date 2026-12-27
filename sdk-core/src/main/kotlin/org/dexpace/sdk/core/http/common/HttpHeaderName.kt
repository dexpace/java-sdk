/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.common

import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * An interned, case-insensitive HTTP header name.
 *
 * Two [HttpHeaderName] instances are considered equal when their [canonicalName]
 * forms match. The original case supplied to [fromString] is preserved in
 * [rawName] so it can be used on the wire or in logs, but identity, hashing
 * and equality are driven entirely by the lower-cased form.
 *
 * All instances returned by [fromString] (and by the well-known constants below) are
 * interned through a process-wide [java.util.concurrent.ConcurrentHashMap], so repeated
 * lookups of the same name return the same instance. The case-preserving form of the
 * first caller to intern a given name "wins"; subsequent lookups with different casing
 * yield the same shared instance.
 *
 * Whitespace is trimmed from the input before interning, and the name is validated: a blank name,
 * or one carrying an interior control character or a non-ASCII byte, is rejected (see [fromString]).
 *
 * Designed for Java 8 bytecode compatibility — no APIs newer than Java 8 are used.
 */
public class HttpHeaderName private constructor(
    /** The original, case-preserved form of the name as supplied to [fromString]. */
    public val rawName: String,
    /** The lower-cased (US locale) form used for hashing and equality. */
    public val canonicalName: String,
) {
    override fun equals(other: Any?): Boolean =
        this === other || (other is HttpHeaderName && canonicalName == other.canonicalName)

    override fun hashCode(): Int = canonicalName.hashCode()

    /** Returns the case-preserved form, suitable for wire emission and logging. */
    override fun toString(): String = rawName

    public companion object {
        // The intern map MUST be declared (and initialised) before the well-known
        // constants below, because every constant's initialiser calls `fromString`
        // which reads `INTERN`. Kotlin emits companion-object initialisers in
        // textual order; placing `INTERN` later would cause an NPE during class
        // init and surface as `ExceptionInInitializerError` / `NoClassDefFoundError`
        // on the very first access.
        private val INTERN: ConcurrentHashMap<String, HttpHeaderName> = ConcurrentHashMap()

        // --- Well-known header constants --------------------------------------------------
        // Exposed as @JvmField so Java sees them as static fields rather than getters.

        @JvmField public val ACCEPT: HttpHeaderName = of("Accept")

        @JvmField public val ACCEPT_CHARSET: HttpHeaderName = of("Accept-Charset")

        @JvmField public val ACCEPT_ENCODING: HttpHeaderName = of("Accept-Encoding")

        @JvmField public val ACCEPT_LANGUAGE: HttpHeaderName = of("Accept-Language")

        @JvmField public val ACCEPT_RANGES: HttpHeaderName = of("Accept-Ranges")

        @JvmField public val ACCESS_CONTROL_ALLOW_CREDENTIALS: HttpHeaderName =
            of("Access-Control-Allow-Credentials")

        @JvmField public val ACCESS_CONTROL_ALLOW_HEADERS: HttpHeaderName = of("Access-Control-Allow-Headers")

        @JvmField public val ACCESS_CONTROL_ALLOW_METHODS: HttpHeaderName = of("Access-Control-Allow-Methods")

        @JvmField public val ACCESS_CONTROL_ALLOW_ORIGIN: HttpHeaderName = of("Access-Control-Allow-Origin")

        @JvmField public val ACCESS_CONTROL_EXPOSE_HEADERS: HttpHeaderName = of("Access-Control-Expose-Headers")

        @JvmField public val ACCESS_CONTROL_MAX_AGE: HttpHeaderName = of("Access-Control-Max-Age")

        @JvmField public val ACCESS_CONTROL_REQUEST_HEADERS: HttpHeaderName =
            of("Access-Control-Request-Headers")

        @JvmField public val ACCESS_CONTROL_REQUEST_METHOD: HttpHeaderName = of("Access-Control-Request-Method")

        @JvmField public val AGE: HttpHeaderName = of("Age")

        @JvmField public val ALLOW: HttpHeaderName = of("Allow")

        @JvmField public val AUTHORIZATION: HttpHeaderName = of("Authorization")

        @JvmField public val CACHE_CONTROL: HttpHeaderName = of("Cache-Control")

        @JvmField public val CONNECTION: HttpHeaderName = of("Connection")

        @JvmField public val CONTENT_DISPOSITION: HttpHeaderName = of("Content-Disposition")

        @JvmField public val CONTENT_ENCODING: HttpHeaderName = of("Content-Encoding")

        @JvmField public val CONTENT_LANGUAGE: HttpHeaderName = of("Content-Language")

        @JvmField public val CONTENT_LENGTH: HttpHeaderName = of("Content-Length")

        @JvmField public val CONTENT_LOCATION: HttpHeaderName = of("Content-Location")

        @JvmField public val CONTENT_MD5: HttpHeaderName = of("Content-MD5")

        @JvmField public val CONTENT_RANGE: HttpHeaderName = of("Content-Range")

        @JvmField public val CONTENT_SECURITY_POLICY: HttpHeaderName = of("Content-Security-Policy")

        @JvmField public val CONTENT_TYPE: HttpHeaderName = of("Content-Type")

        @JvmField public val COOKIE: HttpHeaderName = of("Cookie")

        @JvmField public val DATE: HttpHeaderName = of("Date")

        @JvmField public val ETAG: HttpHeaderName = of("ETag")

        @JvmField public val EXPECT: HttpHeaderName = of("Expect")

        @JvmField public val EXPIRES: HttpHeaderName = of("Expires")

        @JvmField public val FORWARDED: HttpHeaderName = of("Forwarded")

        @JvmField public val FROM: HttpHeaderName = of("From")

        @JvmField public val HOST: HttpHeaderName = of("Host")

        /** Standard idempotency header (`Idempotency-Key`) for safely retrying non-idempotent requests. */
        @JvmField public val IDEMPOTENCY_KEY: HttpHeaderName = of("Idempotency-Key")

        @JvmField public val IF_MATCH: HttpHeaderName = of("If-Match")

        @JvmField public val IF_MODIFIED_SINCE: HttpHeaderName = of("If-Modified-Since")

        @JvmField public val IF_NONE_MATCH: HttpHeaderName = of("If-None-Match")

        @JvmField public val IF_RANGE: HttpHeaderName = of("If-Range")

        @JvmField public val IF_UNMODIFIED_SINCE: HttpHeaderName = of("If-Unmodified-Since")

        @JvmField public val LAST_MODIFIED: HttpHeaderName = of("Last-Modified")

        @JvmField public val LINK: HttpHeaderName = of("Link")

        @JvmField public val LOCATION: HttpHeaderName = of("Location")

        @JvmField public val MAX_FORWARDS: HttpHeaderName = of("Max-Forwards")

        @JvmField public val ORIGIN: HttpHeaderName = of("Origin")

        @JvmField public val PRAGMA: HttpHeaderName = of("Pragma")

        @JvmField public val PROXY_AUTHENTICATE: HttpHeaderName = of("Proxy-Authenticate")

        @JvmField public val PROXY_AUTHORIZATION: HttpHeaderName = of("Proxy-Authorization")

        @JvmField public val RANGE: HttpHeaderName = of("Range")

        @JvmField public val REFERER: HttpHeaderName = of("Referer")

        @JvmField public val REFERRER_POLICY: HttpHeaderName = of("Referrer-Policy")

        @JvmField public val RETRY_AFTER: HttpHeaderName = of("Retry-After")

        @JvmField public val SERVER: HttpHeaderName = of("Server")

        @JvmField public val SET_COOKIE: HttpHeaderName = of("Set-Cookie")

        @JvmField public val STRICT_TRANSPORT_SECURITY: HttpHeaderName = of("Strict-Transport-Security")

        @JvmField public val TE: HttpHeaderName = of("TE")

        @JvmField public val TRAILER: HttpHeaderName = of("Trailer")

        @JvmField public val TRANSFER_ENCODING: HttpHeaderName = of("Transfer-Encoding")

        @JvmField public val UPGRADE: HttpHeaderName = of("Upgrade")

        @JvmField public val USER_AGENT: HttpHeaderName = of("User-Agent")

        @JvmField public val VARY: HttpHeaderName = of("Vary")

        @JvmField public val VIA: HttpHeaderName = of("Via")

        @JvmField public val WARNING: HttpHeaderName = of("Warning")

        @JvmField public val WWW_AUTHENTICATE: HttpHeaderName = of("WWW-Authenticate")

        @JvmField public val X_CONTENT_TYPE_OPTIONS: HttpHeaderName = of("X-Content-Type-Options")

        @JvmField public val X_FORWARDED_FOR: HttpHeaderName = of("X-Forwarded-For")

        @JvmField public val X_FORWARDED_HOST: HttpHeaderName = of("X-Forwarded-Host")

        @JvmField public val X_FORWARDED_PROTO: HttpHeaderName = of("X-Forwarded-Proto")

        @JvmField public val X_FRAME_OPTIONS: HttpHeaderName = of("X-Frame-Options")

        @JvmField public val X_REQUEST_ID: HttpHeaderName = of("X-Request-Id")

        /** Server retry-override header (`X-Should-Retry`) indicating whether a response should be retried. */
        @JvmField public val X_SHOULD_RETRY: HttpHeaderName = of("X-Should-Retry")

        @JvmField public val X_XSS_PROTECTION: HttpHeaderName = of("X-XSS-Protection")

        // Microsoft retry headers — consumed by Retry.
        @JvmField public val RETRY_AFTER_MS: HttpHeaderName = of("retry-after-ms")

        @JvmField public val X_MS_RETRY_AFTER_MS: HttpHeaderName = of("x-ms-retry-after-ms")

        @JvmField public val X_MS_REQUEST_ID: HttpHeaderName = of("x-ms-request-id")

        @JvmField public val X_MS_CLIENT_REQUEST_ID: HttpHeaderName = of("x-ms-client-request-id")

        @JvmField public val X_MS_CORRELATION_REQUEST_ID: HttpHeaderName = of("x-ms-correlation-request-id")

        /**
         * Returns an interned [HttpHeaderName] for [name].
         *
         * The input is trimmed of leading/trailing whitespace before being normalised to
         * lower-case (US locale) for the interning key. The case-preserved form of the
         * first caller to intern a given key wins; subsequent calls with different casing
         * yield the same shared instance.
         *
         * The name is validated up front by [requireValidHeaderName]: a blank name, or one whose
         * trimmed form contains an interior control character (CR, LF, NUL, or any other C0/DEL
         * byte) or a non-ASCII byte (code point >= 0x80), is rejected with an
         * [IllegalArgumentException]. This is the same guard the String-keyed [Headers.Builder] API
         * applies, so an interned name carried through the typed header API is guaranteed to be
         * printable ASCII — control-character-free (it cannot reach a transport as a header-splitting
         * vector) and free of the non-ASCII bytes no reference transport can encode.
         *
         * @throws IllegalArgumentException if [name] is blank, or contains a control character or a
         *   non-ASCII byte
         */
        @JvmStatic
        public fun of(name: String): HttpHeaderName {
            // requireValidHeaderName trims and validates, returning the trimmed form so we do not
            // trim a second time before interning.
            val trimmed = requireValidHeaderName(name)
            val key = trimmed.lowercase(Locale.US)
            // computeIfAbsent is available on Java 8.
            return INTERN.computeIfAbsent(key) { HttpHeaderName(trimmed, key) }
        }
    }
}
