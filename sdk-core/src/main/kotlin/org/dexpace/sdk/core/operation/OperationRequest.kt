/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.operation

import org.dexpace.sdk.core.http.common.Headers
import org.dexpace.sdk.core.http.common.QueryParams
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestBody
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.serde.Serde
import java.io.IOException

/**
 * SPI that projects an operation's typed inputs onto an HTTP request.
 *
 * A thin generated service implements this once per operation, exposing where each input
 * belongs on the wire — **path**, **query**, **header**, or **body** — plus per-operation
 * [options] (operation name, security requirement, retry budget, timeouts, attributes), and
 * [toRequest] assembles the [Request]. Generated code never performs URL string surgery:
 * cursors, page numbers, and operation arguments flow through the typed projections below
 * (and through [QueryParams] / [Headers]) rather than being spliced into a URL.
 *
 * Only [method] and [pathTemplate] are required; the projections and [options] default to empty
 * so a parameterless operation overrides almost nothing:
 *
 * ```kotlin
 * class ListPets(private val limit: Int?) : OperationRequest {
 *     override val method = Method.GET
 *     override val pathTemplate = "/pets"
 *     override val options = RequestOptions.builder().operationName("ListPets").build()
 *     override fun queryParams() =
 *         QueryParams.builder().apply { limit?.let { set("limit", it.toString()) } }.build()
 * }
 *
 * val request = ListPets(limit = 20).toRequest("https://api.example.com", serde)
 * ```
 *
 * ## Path templates
 *
 * Two placeholder forms are supported in [pathTemplate]:
 * - `{name}` encodes its value as a single path segment (percent-encoding `/`, `?`, `#`, `%`,
 *   and every other non-unreserved character).
 * - `{+name}` encodes each `/`-delimited segment separately, preserving literal `/` separators
 *   while still percent-encoding `?`, `#`, `%`, and every other non-unreserved character so a
 *   parameter value cannot terminate the path or smuggle pre-encoded dots.
 *
 * Parameter values must be non-empty in both forms, and no segment of the assembled path may
 * resolve to `.` or `..` (counting `%2e`/`%2E` in the template as a dot).
 *
 * ## Bodies
 *
 * [body] receives the caller's [Serde] so every body representation uses the existing
 * [RequestBody] factories directly: JSON via [RequestBody.encoded], forms via
 * [RequestBody.form], multipart payloads via [org.dexpace.sdk.core.http.request.MultipartBody],
 * and files via [RequestBody.create].
 */
public interface OperationRequest {
    /** The HTTP method for this operation. */
    public val method: Method

    /**
     * The path template, relative to the base URL, with `{name}` (single-segment) or `{+name}`
     * (multi-segment, preserving `/`) placeholders for path parameters — e.g. `/pets/{petId}` or
     * `/files/{+path}`. A leading `/` is optional.
     */
    public val pathTemplate: String

    /**
     * Operational call options for this operation (operation name, security requirement, retry
     * budget, timeouts, attributes). [toRequest] attaches these to [Request.options] so every send
     * path and paginator honors them automatically without a separate argument.
     */
    public val options: RequestOptions get() = RequestOptions.EMPTY

    /**
     * Decoded path-parameter values keyed by placeholder name (without any leading `+`). Every
     * placeholder in [pathTemplate] must have a non-empty entry.
     */
    public fun pathParams(): Map<String, String> = emptyMap()

    /** Query parameters to append to the URL. */
    public fun queryParams(): QueryParams = QueryParams.EMPTY

    /** Headers to set on the request. */
    public fun headers(): Headers = Headers.EMPTY

    /**
     * Builds the request body using [serde], or returns `null` for a bodyless operation.
     *
     * May throw [IOException] (for example when opening a file-backed body); [toRequest] wraps it
     * in [org.dexpace.sdk.core.serde.SerializationException] with `mayHaveReachedServer = false`.
     */
    @Throws(IOException::class)
    public fun body(serde: Serde): RequestBody? = null

    /**
     * Assembles the [Request] for this operation against [baseUrl] (e.g.
     * `https://api.example.com` or `https://api.example.com/v1`), attaching [options] to
     * [Request.options] and building the body with [serde]. A trailing `/` on [baseUrl] is trimmed
     * before the resolved path is joined. If [baseUrl] already carries a query (e.g. a signed/SAS
     * base such as `https://host/c?sig=…`), the resolved path is inserted before it and this
     * operation's query is appended after it.
     *
     * @throws IllegalArgumentException if a placeholder in [pathTemplate] has no [pathParams]
     *   entry or an empty value, if the assembled path contains a `.` or `..` segment, if
     *   [baseUrl] carries a fragment (`#…`), or if [baseUrl] resolves to a malformed URL.
     * @throws org.dexpace.sdk.core.serde.SerializationException if [body] fails to encode or open
     *   its source (with `mayHaveReachedServer = false`).
     */
    public fun toRequest(
        baseUrl: String,
        serde: Serde,
    ): Request = OperationRequestAssembler.assemble(baseUrl, this, serde)
}
