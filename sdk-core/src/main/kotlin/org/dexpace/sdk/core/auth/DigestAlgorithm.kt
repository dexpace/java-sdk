/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.auth

/**
 * Digest auth algorithms supported by [HttpDigestAuthenticator], ordered from strongest to
 * weakest (RFC 7616).
 *
 * An `-sess` variant computes HA1 as `H(H(username:realm:password):nonce:cnonce)` using the
 * session's initial client nonce. Non-session variants compute HA1 as `H(username:realm:password)`.
 *
 * [jcaAlgorithm] is passed to `MessageDigest.getInstance(...)`; [wireName] is the RFC 7616 header
 * spelling (e.g. `SHA-256-sess`). Unsupported algorithms such as `SHA-512-256` return `null` from
 * [parse].
 */
internal enum class DigestAlgorithm(
    val jcaAlgorithm: String,
    val isSessionVariant: Boolean,
    val wireName: String,
) {
    SHA_256("SHA-256", false, "SHA-256"),
    SHA_256_SESS("SHA-256", true, "SHA-256-sess"),
    MD5("MD5", false, "MD5"),
    MD5_SESS("MD5", true, "MD5-sess"),
    ;

    companion object {
        /**
         * Parses the RFC 7616 `algorithm` parameter (case-insensitive). Returns `null` for
         * unsupported algorithms.
         */
        @JvmSynthetic
        internal fun parse(raw: String): DigestAlgorithm? =
            entries.firstOrNull { it.wireName.equals(raw, ignoreCase = true) }
    }
}
