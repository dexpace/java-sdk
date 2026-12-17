/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.transport.okhttp

import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate

/**
 * Returns a fresh self-signed certificate for `localhost` and `127.0.0.1` as the two
 * `HandshakeCertificates` a TLS test needs: the server's, holding it for a `MockWebServer` serving
 * HTTPS directly or inside a `CONNECT` tunnel, and the client's, trusting that certificate alone.
 */
internal fun localhostCerts(): Pair<HandshakeCertificates, HandshakeCertificates> {
    val held =
        HeldCertificate.Builder()
            .addSubjectAlternativeName("localhost")
            .addSubjectAlternativeName("127.0.0.1")
            .build()
    val serverCerts = HandshakeCertificates.Builder().heldCertificate(held).build()
    val clientCerts = HandshakeCertificates.Builder().addTrustedCertificate(held.certificate).build()
    return serverCerts to clientCerts
}
