/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.response

import org.dexpace.sdk.core.SdkBuilder
import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.client.toSdkException
import org.dexpace.sdk.core.http.common.Headers
import org.dexpace.sdk.core.http.common.HttpHeaderName
import org.dexpace.sdk.core.http.common.Protocol
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.instrumentation.UrlRedactor
import org.dexpace.sdk.core.internal.checkRequired
import java.io.Closeable
import java.io.IOException
import java.util.Locale

/**
 * Immutable HTTP response produced by a transport.
 *
 * Constructed exclusively through [Builder]. Use [newBuilder] for non-destructive mutation.
 * Responses compare by reference identity (`equals`/`hashCode` are inherited from [Any]) because
 * a response owns a live stream/connection handle.
 *
 * [toString] redacts the request URL via [UrlRedactor.redact] and renders [headers] through its
 * redacted form so credentials never appear in diagnostic output.
 *
 * Implements [Closeable] so callers can release the response body in a `use {}` /
 * try-with-resources block. [close] is idempotent and forwards to the body.
 *
 * ## Thread-safety
 *
 * The header/metadata surface is immutable and safe to share. The [body] may carry single-use
 * stream state — see [ResponseBody] for that contract.
 *
 * @property request Request that produced this response.
 * @property protocol Wire protocol negotiated for the exchange.
 * @property status Parsed HTTP status.
 * @property reasonPhrase Reason phrase from the status line, or `null` if absent.
 * @property headers Response headers; may be empty but never `null`.
 * @property body Response body; never `null` ([ResponseBody.EMPTY] for responses without a payload).
 */
public class Response private constructor(
    public val request: Request,
    public val protocol: Protocol,
    public val status: Status,
    public val reasonPhrase: String?,
    public val headers: Headers,
    public val body: ResponseBody,
) : Closeable {
    /**
     * Internal abort handle attached before delivery: the owning [Call] on a pipeline call, a
     * [CompositeAbortHandle] when that call got the response elsewhere, or a transport's [Runnable] on
     * `Call.NONE`. Stays outside [toString] (SD-27).
     */
    @Volatile
    @get:JvmSynthetic
    @set:JvmSynthetic
    internal var abortHandle: Any? = null

    /** True when [status] is in the 1xx informational range. */
    public val isInformational: Boolean get() = status.isInformational

    /** True when [status] is in the 2xx success range. */
    public val isSuccessful: Boolean get() = status.isSuccessful

    /** True when [status] is in the 3xx redirect range. */
    public val isRedirect: Boolean get() = status.isRedirect

    /** True when [status] is in the 4xx client-error range. */
    public val isClientError: Boolean get() = status.isClientError

    /** True when [status] is in the 5xx server-error range. */
    public val isServerError: Boolean get() = status.isServerError

    /** True when [status] is in the 4xx–5xx error range. */
    public val isError: Boolean get() = status.isError

    /** Returns a new [Builder] initialized with this response's data. */
    public fun newBuilder(): Builder = Builder(this)

    /**
     * Renders a diagnostic summary with redacted URL and headers (e.g.
     * `Response(HTTP/1.1 200 OK, GET https://h/x, headers={…})`).
     */
    override fun toString(): String =
        buildString {
            append("Response(")
            append(protocol.toString().uppercase(Locale.US)).append(' ').append(status.code)
            val reason = reasonPhrase?.takeIf { it.isNotEmpty() } ?: status.name
            if (reason != null) {
                append(' ').append(reason)
            }
            append(", ").append(request.method.name).append(' ').append(UrlRedactor.redact(request.url))
            append(", headers=").append(headers)
            append(')')
        }

    /**
     * Closes the response body and releases any transport resources. Idempotent — the
     * underlying body is expected to no-op on a second close. After this call the body
     * cannot be read.
     *
     * @throws org.dexpace.sdk.core.errors.SdkException If the body's close fails with an I/O error.
     */
    override fun close() {
        try {
            closeBody()
        } catch (io: IOException) {
            throw io.toSdkException()
        }
    }

    /**
     * Internal close retaining [IOException] for the engine, error-response capture, and
     * suppression helpers that convert only at the caller boundary.
     */
    @JvmSynthetic
    @Throws(IOException::class)
    internal fun closeBody() {
        try {
            body.close()
        } finally {
            val handle = abortHandle
            if (handle != null) {
                abortHandle = null
                releaseAbortHandle(handle)
            }
        }
    }

    /**
     * Returns a copy of this response carrying [body] and transfers any active [abortHandle] onto
     * the returned response (clearing it on this instance). Used by wrappers that keep reading the
     * underlying exchange (such as [peek] and logging observers); callers that materialize and
     * detach from the live exchange (such as [buffer]) call [closeBody] first so no handle moves.
     */
    @JvmSynthetic
    internal fun withBody(body: ResponseBody): Response {
        val copy = Response(request, protocol, status, reasonPhrase, headers, body)
        val handle = abortHandle
        if (handle != null) {
            copy.abortHandle = handle
            abortHandle = null
        }
        return copy
    }

    /**
     * Fires the delivered response's abort handle, if any, without clearing the response body
     * (used by cross-thread SSE close, SD-83, and nested-pipeline abort tests, SD-45).
     */
    @JvmSynthetic
    internal fun fireAbortHandle() = fireAbortHandle(abortHandle)

    /**
     * Mutable builder for [Response]. Implements the generic [SdkBuilder] contract so it can be
     * driven by builder-folding helpers.
     */
    public class Builder : SdkBuilder<Response> {
        private var request: Request? = null
        private var protocol: Protocol? = null
        private var status: Status? = null
        private var reasonPhrase: String? = null
        private var headersBuilder: Headers.Builder = Headers.Builder()
        private var body: ResponseBody = ResponseBody.EMPTY
        private var source: Response? = null

        /**
         * Creates an empty builder.
         */
        public constructor()

        /**
         * Creates a builder initialized with the data from [response].
         *
         * @param response The response to copy data from.
         */
        public constructor(response: Response) {
            request = response.request
            protocol = response.protocol
            status = response.status
            reasonPhrase = response.reasonPhrase
            headersBuilder = response.headers.newBuilder()
            body = response.body
            source = response
        }

        /** Sets the request that initiated this response. */
        public fun request(request: Request): Builder =
            apply {
                this.request = request
            }

        /** Sets the protocol used for the response (e.g., HTTP/1.1). */
        public fun protocol(protocol: Protocol): Builder =
            apply {
                this.protocol = protocol
            }

        /** Sets the HTTP status code. */
        public fun status(status: Status): Builder =
            apply {
                this.status = status
            }

        /** Sets the HTTP reason phrase. */
        public fun reasonPhrase(reasonPhrase: String): Builder =
            apply {
                this.reasonPhrase = reasonPhrase
            }

        /** Adds a header with the specified name and value. */
        public fun addHeader(
            name: String,
            value: String,
        ): Builder =
            apply {
                headersBuilder.add(name, value)
            }

        /** Adds a header with the specified name and values list. */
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

        /** Sets the response headers. */
        public fun headers(headers: Headers): Builder =
            apply {
                headersBuilder = headers.newBuilder()
            }

        /** Sets the response body. Omit (or pass [ResponseBody.EMPTY]) for a response with no payload. */
        public fun body(body: ResponseBody): Builder =
            apply {
                this.body = body
            }

        /**
         * Builds the [Response].
         *
         * @throws IllegalStateException when required fields are missing.
         */
        override fun build(): Response =
            Response(
                request = checkRequired("request", request),
                protocol = checkRequired("protocol", protocol),
                status = checkRequired("status", status),
                reasonPhrase = reasonPhrase,
                headers = headersBuilder.build(),
                body = body,
            ).also { copy ->
                // A copy with the same body reads the same exchange. One given another body, or none, may
                // outlive that exchange or be kept beyond it, so it holds nothing of the call behind it.
                val original = source
                if (original != null && original.body === body && original.abortHandle != null) {
                    copy.abortHandle = original.abortHandle
                }
            }
    }

    public companion object {
        /**
         * Returns a fresh empty [Builder]. Java-friendly entry point matching the
         * `Response.builder()` idiom.
         */
        @JvmStatic
        public fun builder(): Builder = Builder()
    }
}
