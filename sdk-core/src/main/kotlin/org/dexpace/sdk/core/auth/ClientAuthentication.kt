/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.auth

/**
 * How [ClientCredentialsGrant] presents `client_id` and `client_secret` to the OAuth 2.0 token
 * endpoint (RFC 6749 §2.3).
 */
public enum class ClientAuthentication {
    /**
     * Sends credentials in an `Authorization: Basic …` header, form-encoding `client_id` and
     * `client_secret` before Base64 per RFC 6749 §2.3.1 (default).
     *
     * When the token endpoint is on a different origin from the API being called, register the
     * token endpoint's origin with `HttpPipeline.Builder.addTrustedOrigin(...)` so the side
     * pipeline allows the `Authorization` header (TRUST-8).
     */
    BASIC,

    /**
     * Sends `client_id` and `client_secret` as form fields in the
     * `application/x-www-form-urlencoded` request body (RFC 6749 §2.3.1).
     */
    REQUEST_BODY,
}
