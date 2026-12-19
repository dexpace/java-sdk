/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.transport.okhttp.internal

import okhttp3.Authenticator
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.Route

/**
 * An OkHttp `proxyAuthenticator` that passes [delegate] only the `407` challenges a proxy sent,
 * and answers every other `407` with `null`, so that OkHttp returns it to the caller unanswered.
 * `OkHttpTransport.Builder` wraps the authenticator that answers with the proxy credentials of
 * its `ProxyOptions` in one. A client handed to `OkHttpTransport.create` keeps its own
 * `proxyAuthenticator`, and the KDoc of `create` shows a caller the same check.
 *
 * OkHttp hands the proxy authenticator two kinds of `407`: the proxy's answer to the `CONNECT`
 * that opens a tunnel (preceded by a synthetic challenge, for preemptive credentials), and any
 * `407` an exchange receives on a route through an HTTP proxy (on any other route OkHttp fails the
 * call instead). Inside a tunnel that exchange is with the origin server, so answering it would
 * send the proxy's credentials to the origin (`TRANSPORT-30` in `docs/product-spec.md`). A
 * challenge is the proxy's when either holds:
 * - It answers a `CONNECT` that carried no TLS handshake and did not run over HTTP/2 prior
 *   knowledge. OkHttp reads the tunnel's own `CONNECT` exchange as HTTP/1.x before any TLS,
 *   whereas an exchange inside a TLS tunnel carries its handshake and one inside a cleartext
 *   (h2c) tunnel runs over HTTP/2 prior knowledge, so a `CONNECT` the caller sends through the
 *   tunnel is answered by the origin.
 * - Its route does not tunnel, so the proxy itself received the request. With no route, whether
 *   the request tunnelled is unknown, and only a tunnel's `CONNECT` challenge is passed on.
 */
internal class TunnelGatedProxyAuthenticator(
    private val delegate: Authenticator,
) : Authenticator {
    override fun authenticate(
        route: Route?,
        response: Response,
    ): Request? {
        val isTunnelHandshake =
            response.request.method == "CONNECT" &&
                response.handshake == null &&
                // `OkHttpTransport.Builder.build` keeps OkHttp's default protocols, so its client
                // never opens an h2c tunnel; this keeps the check right for any protocol list,
                // which `TunnelGatedProxyAuthenticatorTest` pins by direct call.
                response.protocol != Protocol.H2_PRIOR_KNOWLEDGE
        val isProxyChallenge = isTunnelHandshake || (route != null && !route.requiresTunnel())
        return if (isProxyChallenge) delegate.authenticate(route, response) else null
    }
}
