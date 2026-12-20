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
import java.util.Base64

/**
 * Stateless up-front RFC 7617 HTTP Basic [Authenticator] (SD-57, AUTH-14, AUTH-41, AUTH-45).
 *
 * Encodes `Basic ` + Base64(UTF-8 of `user:password`) once at construction and writes it to the
 * `Authorization` header on every authenticated request without per-call encoding allocation.
 *
 * ## Validation
 * [user] and [password] are validated as non-empty (permitting whitespace-only credentials per
 * RFC 7617 / AUTH-14); [scheme] must be non-blank.
 *
 * ## Thread-safety and redaction
 * Immutable after construction. [toString] names [scheme] and the `Authorization` header placement
 * and never prints [user], [password], or the encoded value.
 *
 * @property scheme security scheme name matched against [SecurityRequirement] alternatives.
 * @param user username for Basic authentication; must not be empty.
 * @param password password for Basic authentication; must not be empty.
 * @throws IllegalArgumentException if [scheme] is blank or [user] or [password] is empty.
 */
public class HttpBasicAuthenticator(
    override val scheme: String,
    user: String,
    password: String,
) : Authenticator {
    private val headerValue: String

    init {
        require(scheme.isNotBlank()) { "scheme must not be blank" }
        // Non-empty (not non-blank) per RFC 7617 / AUTH-14: whitespace-only values are permitted.
        require(user.isNotEmpty()) { "user must not be empty" }
        require(password.isNotEmpty()) { "password must not be empty" }
        val encoded = Base64.getEncoder().encodeToString("$user:$password".toByteArray(Charsets.UTF_8))
        headerValue = "Basic $encoded"
    }

    override fun authenticate(
        request: Request,
        call: Call,
        scopes: List<String>,
    ): Request = request.newBuilder().setHeader(HttpHeaderName.AUTHORIZATION, headerValue).build()

    override fun toString(): String = "HttpBasicAuthenticator(scheme=$scheme, header=Authorization)"
}
