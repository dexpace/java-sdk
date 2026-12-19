/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.transport.okhttp.internal

import okhttp3.Authenticator
import okhttp3.Credentials
import okhttp3.Protocol

/**
 * The `proxyAuthenticator` the KDoc of `OkHttpTransport.create` shows a caller, with its `user` and
 * `password` as parameters and its condition laid out as ktlint requires. It sits in a file of its
 * own so that `TunnelGatedProxyAuthenticatorTest`, which runs it against the gate's rows, can also
 * read its text and compare it with the KDoc's, whitespace aside.
 */
internal fun documentedProxyAuthenticator(
    user: String,
    password: String,
): Authenticator =
    Authenticator { route, response ->
        val request = response.request
        // The proxy reads a request on a route that does not tunnel, and the tunnel's own
        // CONNECT, which OkHttp sends before any TLS handshake and not over HTTP/2 prior
        // knowledge. Any other 407 comes from the origin, through the tunnel.
        val fromProxy =
            route?.requiresTunnel() == false ||
                (
                    request.method == "CONNECT" && response.handshake == null &&
                        response.protocol != Protocol.H2_PRIOR_KNOWLEDGE
                )
        if (!fromProxy || request.header("Proxy-Authorization") != null) {
            null
        } else {
            request.newBuilder().header("Proxy-Authorization", Credentials.basic(user, password)).build()
        }
    }
