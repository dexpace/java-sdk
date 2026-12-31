/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.auth

import org.dexpace.sdk.core.internal.immutableMap
import java.util.Objects

/**
 * A single challenge parsed from a `WWW-Authenticate` or `Proxy-Authenticate` header.
 *
 * One header may contain multiple challenges (comma-separated at the top level); each
 * challenge has a [scheme] (e.g. `basic`, `digest`, `bearer`) and a map of auth-params
 * (`realm`, `nonce`, `qop`, `opaque`, `algorithm`, ...). Both scheme and parameter names
 * are normalised to lower case for case-insensitive lookup; quoted-string values have
 * their surrounding quotes removed and embedded escapes (`\"`, `\\`) unescaped.
 *
 * Construct via [AuthChallengeParser.parse]. Tokens such as Bearer's `token68` value
 * are recorded under the synthetic key `"token68"`.
 *
 * @property scheme the auth scheme, normalised to lower case.
 * @property parameters unmodifiable auth-param map; keys are lower-cased, values are stored verbatim.
 */
public class AuthChallenge(
    public val scheme: String,
    parameters: Map<String, String>,
) {
    public val parameters: Map<String, String> = immutableMap(parameters)

    /** Value equality on [scheme] and [parameters]. */
    override fun equals(other: Any?): Boolean =
        this === other || (other is AuthChallenge && scheme == other.scheme && parameters == other.parameters)

    /** Hash consistent with [equals]. */
    override fun hashCode(): Int = Objects.hash(scheme, parameters)

    /** Diagnostic representation showing [scheme] and [parameters]. */
    override fun toString(): String = "AuthChallenge(scheme=$scheme, parameters=$parameters)"
}
