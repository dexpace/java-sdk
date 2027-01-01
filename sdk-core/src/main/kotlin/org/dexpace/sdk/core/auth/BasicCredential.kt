/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.auth

import java.util.Base64

/**
 * The `Basic` credential for [user] and [password]: `Basic ` and the base64 of their UTF-8
 * `user:password` (AUTH-14). [user] must be non-empty, whitespace-only included, and hold no `:`,
 * which RFC 7617 section 2 makes invalid: a server splits the pair at the first colon, so `al:ice`
 * with `pw` would authenticate user `al` with password `ice:pw`. [password] may be anything, also
 * empty, which an API that takes its key as the user name asks for.
 * [userLabel] is the user argument's name in the caller's API, for the error message.
 *
 * @throws IllegalArgumentException if [user] is empty or contains `:`.
 */
@JvmSynthetic
internal fun basicCredential(
    userLabel: String,
    user: String,
    password: String,
): String {
    require(user.isNotEmpty()) { "$userLabel must not be empty" }
    require(':' !in user) { "$userLabel must not contain ':' (RFC 7617 section 2)" }
    return "Basic " + Base64.getEncoder().encodeToString("$user:$password".toByteArray(Charsets.UTF_8))
}
