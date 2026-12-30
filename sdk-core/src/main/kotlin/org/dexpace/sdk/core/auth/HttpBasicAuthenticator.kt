/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.auth

import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.http.common.HttpHeaderName
import org.dexpace.sdk.core.http.request.Request

/**
 * Stateless up-front RFC 7617 HTTP Basic [Authenticator] (SD-57, AUTH-14, AUTH-41, AUTH-45).
 *
 * Encodes `Basic ` + Base64(UTF-8 of `user:password`) once at construction and writes it to the
 * `Authorization` header on every authenticated request without per-call encoding allocation.
 *
 * ## Validation
 * [username] must be non-empty (whitespace-only is allowed) and must not contain `:`, which RFC 7617
 * section 2 makes invalid (AUTH-14); [scheme] must be non-blank. [password] may be empty, as for an
 * API that takes its key as the user name.
 *
 * ## Thread-safety and redaction
 * Immutable after construction. [toString] names [scheme] and the `Authorization` header placement
 * and never prints [username], [password], or the encoded value.
 *
 * @property scheme security scheme name matched against [SecurityRequirement] alternatives.
 * @param username user name for Basic authentication; must not be empty or contain `:`.
 * @param password password for Basic authentication; may be empty.
 * @throws IllegalArgumentException if [scheme] is blank, or [username] is empty or contains `:`.
 */
public class HttpBasicAuthenticator(
    override val scheme: String,
    username: String,
    password: String,
) : Authenticator {
    private val headerValue: String

    init {
        require(scheme.isNotBlank()) { "scheme must not be blank" }
        headerValue = basicCredential("username", username, password)
    }

    override fun authenticate(
        request: Request,
        call: Call,
        scopes: List<String>,
    ): Request = request.newBuilder().setHeader(HttpHeaderName.AUTHORIZATION, headerValue).build()

    override fun toString(): String = "HttpBasicAuthenticator(scheme=$scheme, header=Authorization)"
}
