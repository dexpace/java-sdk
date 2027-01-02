/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.transport.okhttp.internal

import java.io.InputStream
import java.net.InetAddress
import java.net.Socket
import javax.net.ssl.SSLSocketFactory

/**
 * [delegate], except that a connected socket it layers TLS over first gets [timeoutMillis], when that is not
 * `null`, as its read timeout, which bounds the handshake. OkHttp sets the socket's timeout for the exchange
 * after it.
 *
 * OkHttp reuses a connection only for a client whose socket factory equals the one it was made with, so two of
 * these are equal when their delegates are.
 */
internal class HandshakeBoundSocketFactory(
    private val delegate: SSLSocketFactory,
    private val timeoutMillis: () -> Int?,
) : SSLSocketFactory() {
    override fun createSocket(
        socket: Socket,
        host: String?,
        port: Int,
        autoClose: Boolean,
    ): Socket {
        timeoutMillis()?.let { socket.soTimeout = it }
        return delegate.createSocket(socket, host, port, autoClose)
    }

    override fun createSocket(
        socket: Socket,
        consumed: InputStream?,
        autoClose: Boolean,
    ): Socket = delegate.createSocket(socket, consumed, autoClose)

    override fun createSocket(): Socket = delegate.createSocket()

    override fun createSocket(
        host: String?,
        port: Int,
    ): Socket = delegate.createSocket(host, port)

    override fun createSocket(
        host: String?,
        port: Int,
        localHost: InetAddress?,
        localPort: Int,
    ): Socket = delegate.createSocket(host, port, localHost, localPort)

    override fun createSocket(
        host: InetAddress?,
        port: Int,
    ): Socket = delegate.createSocket(host, port)

    override fun createSocket(
        address: InetAddress?,
        port: Int,
        localAddress: InetAddress?,
        localPort: Int,
    ): Socket = delegate.createSocket(address, port, localAddress, localPort)

    override fun getDefaultCipherSuites(): Array<String> = delegate.defaultCipherSuites

    override fun getSupportedCipherSuites(): Array<String> = delegate.supportedCipherSuites

    override fun equals(other: Any?): Boolean = other is HandshakeBoundSocketFactory && other.delegate == delegate

    override fun hashCode(): Int = delegate.hashCode()
}
