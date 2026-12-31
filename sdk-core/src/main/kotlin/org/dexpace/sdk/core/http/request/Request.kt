/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.request

import org.dexpace.sdk.core.SdkBuilder
import org.dexpace.sdk.core.http.common.Headers
import org.dexpace.sdk.core.http.common.HttpHeaderName
import org.dexpace.sdk.core.http.common.MediaType
import org.dexpace.sdk.core.instrumentation.UrlRedactor
import org.dexpace.sdk.core.internal.checkRequired
import java.net.MalformedURLException
import java.net.URI
import java.net.URISyntaxException
import java.net.URL
import java.util.Objects

/**
 * Immutable HTTP request the SDK hands to a transport.
 *
 * Constructed exclusively through [Builder]. Use [newBuilder] for non-destructive mutation — it
 * returns a builder pre-filled with this request's fields.
 *
 * [toString] redacts the URL via [UrlRedactor.redact] and renders [headers] through its redacted
 * form so credentials never appear in diagnostic output.
 *
 * ## Thread-safety
 *
 * Instances are immutable and safe to share across threads. The [body], when present, may
 * carry single-use stream state — see [RequestBody] for that contract.
 *
 * ## Equality
 *
 * [url] participates in equality by its external form ([URL.toExternalForm]) — a pure string
 * comparison that performs **no** network I/O. `java.net.URL.equals`/`hashCode` resolve the host
 * via DNS (blocking, and wrong for virtual hosts that share an address), so this type compares
 * URLs textually instead. The remaining wire fields ([method], [headers], [body]) compare by
 * value. [options] is operational metadata (not part of the wire request), so it is excluded from
 * [equals], [hashCode], and [toString].
 *
 * @property method HTTP method on the wire.
 * @property url Fully-resolved target URL.
 * @property headers Request headers; may be empty but never `null`.
 * @property body Request body, or `null` for methods without a payload. A non-`null` body is
 *   only valid on a method that permits one ([Method.permitsRequestBody]); building a `GET`,
 *   `HEAD`, `TRACE`, or `CONNECT` request with a body throws `IllegalArgumentException`.
 * @property options Operational call options carried by this request ([RequestOptions.EMPTY]
 *   unless set). Read once when a pipeline send starts — a hook that mutates them on a rebuilt
 *   request changes nothing in that call. They win over any pipeline default (a derived pipeline's
 *   included), while per-call options or `remove(Retry.ID)` overrule them. A decorator that fills
 *   in a default should inspect [Request.options] first. A request sent through another pipeline
 *   carries these options along (`security` included), so a backup whose `Auth` uses different
 *   schemes needs `newBuilder().options(...)` or it fails with `"No security alternative"`. A
 *   [org.dexpace.sdk.core.client.Sender] that is not a pipeline may ignore them. Excluded from
 *   [equals], [hashCode], and [toString].
 */
public class Request private constructor(
    public val method: Method,
    public val url: URL,
    public val headers: Headers,
    public val body: RequestBody?,
    public val options: RequestOptions,
) {
    /**
     * Compares by value over the wire fields. [url] is compared by its external form (a pure
     * string, no DNS lookup); [method], [headers], and [body] compare structurally; [options] is
     * excluded.
     */
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is Request) return false
        return method == other.method &&
            url.toExternalForm() == other.url.toExternalForm() &&
            headers == other.headers &&
            body == other.body
    }

    /**
     * Hash consistent with [equals]: [url] hashes by its external form (no DNS lookup), the rest
     * of the wire fields by value; [options] is excluded.
     */
    override fun hashCode(): Int = Objects.hash(method, url.toExternalForm(), headers, body)

    /**
     * Renders a diagnostic summary with redacted URL and headers (e.g.
     * `Request(GET https://h/x?token=***, headers={…}, body=application/json, 12 bytes)`).
     * Does not print [options].
     */
    override fun toString(): String =
        buildString {
            append("Request(")
            append(method.name).append(' ').append(UrlRedactor.redact(url))
            append(", headers=").append(headers)
            val reqBody = body
            if (reqBody != null) {
                append(", body=").append(reqBody.mediaType()?.toString() ?: "unknown").append(", ")
                val len = reqBody.contentLength()
                if (len >= 0L) {
                    append(len).append(" bytes")
                } else {
                    append("unknown length")
                }
            }
            append(')')
        }

    /** Returns a new [Builder] initialized with this request's data, including [options]. */
    public fun newBuilder(): Builder = Builder(this)

    /**
     * Returns this request unchanged when [options] is already identical, otherwise a shallow copy
     * sharing [headers] and carrying [options] without allocating a builder.
     */
    @JvmSynthetic
    internal fun withOptions(options: RequestOptions): Request =
        if (options === this.options) {
            this
        } else {
            Request(method, url, headers, body, options)
        }

    /**
     * Mutable builder for [Request]. Implements the generic [SdkBuilder] contract so it can be
     * driven by builder-folding helpers.
     */
    public class Builder : SdkBuilder<Request> {
        private var method: Method? = null
        private var url: URL? = null
        private var headersBuilder: Headers.Builder = Headers.Builder()
        private var body: RequestBody? = null
        private var options: RequestOptions = RequestOptions.EMPTY

        /**
         * Creates a new builder.
         */
        public constructor()

        /**
         * Creates a builder initialized with the data from [request], including its [Request.options].
         *
         * @param request The request to copy data from.
         */
        public constructor(request: Request) {
            method = request.method
            url = request.url
            headersBuilder = request.headers.newBuilder()
            body = request.body
            options = request.options
        }

        /**
         * Sets the operational [options] carried by the built [Request] (defaults to
         * [RequestOptions.EMPTY]).
         *
         * These options are read once when a pipeline send starts (winning over pipeline defaults
         * and overridden by per-call options) and are not part of wire equality or [toString].
         */
        public fun options(options: RequestOptions): Builder =
            apply {
                this.options = options
            }

        /**
         * Sets the HTTP method.
         *
         * @param method HTTP method, e.g., GET, POST.
         */
        public fun method(method: Method): Builder =
            apply {
                this.method = method
            }

        /**
         * Sets the request body, or clears it when [body] is `null`.
         *
         * Passing `null` is the way to drop a body carried over by [newBuilder] — for example
         * when downgrading a body-carrying request to `GET`, `HEAD`, `TRACE`, or `CONNECT`, whose
         * [build] rejects a non-`null` body ([Method.permitsRequestBody] is `false` for them).
         *
         * @param body The request body, or `null` to clear any previously-set body.
         */
        public fun body(body: RequestBody?): Builder =
            apply {
                this.body = body
            }

        /**
         * Sets the URL from a string.
         *
         * Requires the parsed URL to round-trip through [URL.toURI] so unencoded spaces or other
         * illegal URI characters fail fast at construction rather than diverging across transports.
         *
         * @param url The URL as a string.
         * @throws IllegalArgumentException If [url] is not a valid URL or fails [URL.toURI].
         */
        public fun url(url: String): Builder =
            apply {
                val parsed =
                    try {
                        URL(url)
                    } catch (_: MalformedURLException) {
                        // No cause: its message quotes the URL unredacted (XCUT-19).
                        throw IllegalArgumentException("Invalid URL: ${UrlRedactor.origin(url)}")
                    }
                this.url = requireValidUri(parsed)
            }

        /**
         * Sets the URL from a [URI]. Converts via [URI.toURL] and verifies [URL.toURI].
         *
         * @param uri The URI to convert and set.
         * @throws IllegalArgumentException If [uri] cannot be converted to a valid URL.
         */
        public fun url(uri: URI): Builder =
            apply {
                val converted =
                    try {
                        uri.toURL()
                    } catch (_: MalformedURLException) {
                        // A missing protocol handler surfaces as MalformedURLException...
                        throw IllegalArgumentException("Invalid URL: ${UrlRedactor.origin(uri.toString())}")
                    } catch (_: IllegalArgumentException) {
                        // ...while a non-absolute URI throws an unwrapped IllegalArgumentException; both
                        // are re-thrown with only the origin and no cause (XCUT-19).
                        throw IllegalArgumentException("Invalid URL: ${UrlRedactor.origin(uri.toString())}")
                    }
                this.url = requireValidUri(converted)
            }

        /**
         * Sets the URL.
         *
         * Requires [url] to round-trip through [URL.toURI] so unencoded spaces or other illegal
         * URI characters fail fast at construction rather than diverging across transports.
         *
         * @param url The URL as a [URL] object.
         * @throws IllegalArgumentException If [url] fails [URL.toURI].
         */
        public fun url(url: URL): Builder =
            apply {
                this.url = requireValidUri(url)
            }

        /**
         * Internal URL setter for pipeline stages (`OutboundSecretFilter`,
         * [org.dexpace.sdk.core.auth.ApiKeyAuthenticator], and `RedirectStage`) rewriting a URL
         * that was already on a built [Request] or already validated through
         * `UrlResolver.resolveHttpTarget`, bypassing [URL.toURI] so secret stripping never throws
         * on crafted inputs and redirect hops avoid a redundant URI parse.
         */
        @JvmSynthetic
        internal fun rewrittenUrl(url: URL): Builder =
            apply {
                this.url = url
            }

        private fun requireValidUri(url: URL): URL {
            try {
                url.toURI()
            } catch (e: URISyntaxException) {
                // No cause: URISyntaxException.getMessage() quotes the raw URL unredacted (XCUT-19).
                val indexPart = if (e.index >= 0) " at index ${e.index}" else ""
                throw IllegalArgumentException(
                    "Invalid URL (${e.reason}$indexPart): ${UrlRedactor.origin(url)}",
                )
            }
            return url
        }

        /** Adds a header with the specified name and value. */
        public fun addHeader(
            name: String,
            value: String,
        ): Builder =
            apply {
                headersBuilder.add(name, value)
            }

        /** Adds a header with the specified name and values. */
        public fun addHeader(
            name: String,
            values: List<String>,
        ): Builder =
            apply {
                headersBuilder.add(name, values)
            }

        /** Sets a header with the specified name and value, replacing any existing values. */
        public fun setHeader(
            name: String,
            value: String,
        ): Builder =
            apply {
                headersBuilder.set(name, value)
            }

        /** Sets a header with the specified name and values list, replacing any existing values. */
        public fun setHeader(
            name: String,
            values: List<String>,
        ): Builder =
            apply {
                headersBuilder.set(name, values)
            }

        /** Adds a header using a typed [HttpHeaderName] and a single value. */
        public fun addHeader(
            name: HttpHeaderName,
            value: String,
        ): Builder =
            apply {
                headersBuilder.add(name, value)
            }

        /** Adds a header using a typed [HttpHeaderName] and a list of values. */
        public fun addHeader(
            name: HttpHeaderName,
            values: List<String>,
        ): Builder =
            apply {
                headersBuilder.add(name, values)
            }

        /**
         * Convenience overload: adds a header whose value is the wire form of [value].
         * Delegates to [MediaType.toString].
         *
         * @param name The typed header name (e.g. [HttpHeaderName.CONTENT_TYPE]).
         * @param value The media type whose [MediaType.toString] form is used as the header value.
         */
        public fun addHeader(
            name: HttpHeaderName,
            value: MediaType,
        ): Builder =
            apply {
                headersBuilder.add(name, value.toString())
            }

        /** Sets a header using a typed [HttpHeaderName] and a single value, replacing any existing values. */
        public fun setHeader(
            name: HttpHeaderName,
            value: String,
        ): Builder =
            apply {
                headersBuilder.set(name, value)
            }

        /** Sets a header using a typed [HttpHeaderName] and a list of values, replacing any existing values. */
        public fun setHeader(
            name: HttpHeaderName,
            values: List<String>,
        ): Builder =
            apply {
                headersBuilder.set(name, values)
            }

        /**
         * Sets a complete [Headers] instance, replacing all other headers.
         *
         * Re-checks every header value against the strict outbound ASCII rule so inbound obs-text
         * values added via [Headers.Builder.addInbound] cannot be placed on a request.
         *
         * @throws IllegalArgumentException if any header value violates the outbound header grammar.
         */
        public fun headers(headers: Headers): Builder =
            apply {
                headers.requireOutboundValues()
                headersBuilder = headers.newBuilder()
            }

        /** Removes all headers with the specified name. */
        public fun removeHeader(name: String): Builder =
            apply {
                headersBuilder.remove(name)
            }

        /** Removes all headers with the specified typed name. */
        public fun removeHeader(name: HttpHeaderName): Builder =
            apply {
                headersBuilder.remove(name)
            }

        /**
         * Shared implementation for the verb convenience methods: sets [method] and [body]
         * together (bodyless verbs pass `null`).
         */
        private fun verb(
            method: Method,
            body: RequestBody?,
        ): Builder =
            apply {
                this.method = method
                this.body = body
            }

        /**
         * Sets the method to [Method.GET] and clears any previously-set body. Equivalent to
         * `method(Method.GET).body(null)`.
         */
        public fun get(): Builder = verb(Method.GET, null)

        /**
         * Sets the method to [Method.POST] and the body to [body].
         *
         * @param body The request body.
         */
        public fun post(body: RequestBody): Builder = verb(Method.POST, body)

        /**
         * Sets the method to [Method.PUT] and the body to [body].
         *
         * @param body The request body.
         */
        public fun put(body: RequestBody): Builder = verb(Method.PUT, body)

        /**
         * Sets the method to [Method.DELETE] and clears any previously-set body. Equivalent to
         * `method(Method.DELETE).body(null)`.
         *
         * DELETE-with-body remains available explicitly via `.method(Method.DELETE).body(body)`.
         */
        public fun delete(): Builder = verb(Method.DELETE, null)

        /**
         * Sets the method to [Method.HEAD] and clears any previously-set body. Equivalent to
         * `method(Method.HEAD).body(null)`.
         */
        public fun head(): Builder = verb(Method.HEAD, null)

        /**
         * Sets the method to [Method.PATCH] and the body to [body].
         *
         * @param body The request body.
         */
        public fun patch(body: RequestBody): Builder = verb(Method.PATCH, body)

        /**
         * Builds the [Request].
         *
         * When no method was set the method defaults to [Method.GET] — but only if no body is
         * present. A body with no method is a forgotten verb (e.g. a dropped `.post(body)` in a
         * refactor), so it is reported as a missing `method` rather than silently defaulting to
         * GET and then failing the body check below with the misleading "GET must not carry a
         * request body".
         *
         * A body set on a method that forbids one ([Method.permitsRequestBody] is `false` —
         * `GET`, `HEAD`, `TRACE`, `CONNECT`) is rejected here rather than passed to a transport:
         * the two reference transports disagree on the case (OkHttp throws, the JDK builder drops
         * the body and may consume a single-use stream for nothing), so the SDK fails fast at
         * construction with one consistent error instead. To downgrade a body-carrying request to
         * one of these methods, clear the body first with `body(null)`.
         *
         * @return The built request.
         * @throws IllegalStateException If a required field is missing — the `url`, or the `method`
         *         when a body is present.
         * @throws IllegalArgumentException If a body is set on a method that forbids one
         *         ([Method.GET], [Method.HEAD], [Method.TRACE], or [Method.CONNECT]).
         */
        override fun build(): Request {
            val resolvedMethod = method ?: if (body == null) Method.GET else checkRequired("method", method)
            val resolvedUrl = checkRequired("url", url)
            require(body == null || resolvedMethod.permitsRequestBody) {
                "$resolvedMethod must not carry a request body; remove the body or use a " +
                    "method that permits one (POST, PUT, PATCH, DELETE, or OPTIONS)."
            }
            return Request(
                method = resolvedMethod,
                url = resolvedUrl,
                headers = headersBuilder.build(),
                body = body,
                options = options,
            )
        }
    }

    public companion object {
        /**
         * Returns a fresh empty [Builder]. Java-friendly entry point matching the
         * `Request.builder()` idiom.
         */
        @JvmStatic
        public fun builder(): Builder = Builder()

        /**
         * Builds a GET request for [url]. Equivalent to
         * `builder().url(url).get().build()`.
         *
         * @param url The target URL string; throws [IllegalArgumentException] if invalid.
         */
        @JvmStatic
        public fun get(url: String): Request = builder().url(url).get().build()

        /**
         * Builds a POST request for [url] with [body]. Equivalent to
         * `builder().url(url).post(body).build()`.
         *
         * @param url The target URL string; throws [IllegalArgumentException] if invalid.
         * @param body The request body.
         */
        @JvmStatic
        public fun post(
            url: String,
            body: RequestBody,
        ): Request = builder().url(url).post(body).build()

        /**
         * Builds a PUT request for [url] with [body]. Equivalent to
         * `builder().url(url).put(body).build()`.
         *
         * @param url The target URL string; throws [IllegalArgumentException] if invalid.
         * @param body The request body.
         */
        @JvmStatic
        public fun put(
            url: String,
            body: RequestBody,
        ): Request = builder().url(url).put(body).build()

        /**
         * Builds a PATCH request for [url] with [body]. Equivalent to
         * `builder().url(url).patch(body).build()`.
         *
         * @param url The target URL string; throws [IllegalArgumentException] if invalid.
         * @param body The request body.
         */
        @JvmStatic
        public fun patch(
            url: String,
            body: RequestBody,
        ): Request = builder().url(url).patch(body).build()

        /**
         * Builds a DELETE request for [url]. Equivalent to
         * `builder().url(url).delete().build()`.
         *
         * @param url The target URL string; throws [IllegalArgumentException] if invalid.
         */
        @JvmStatic
        public fun delete(url: String): Request = builder().url(url).delete().build()

        /**
         * Builds a HEAD request for [url]. Equivalent to
         * `builder().url(url).head().build()`.
         *
         * @param url The target URL string; throws [IllegalArgumentException] if invalid.
         */
        @JvmStatic
        public fun head(url: String): Request = builder().url(url).head().build()
    }
}
