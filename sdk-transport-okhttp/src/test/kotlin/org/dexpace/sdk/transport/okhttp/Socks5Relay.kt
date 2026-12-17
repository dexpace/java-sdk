/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.transport.okhttp

import java.io.Closeable
import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

/**
 * A SOCKS5 proxy for tests (RFC 1928): it accepts each connection without authentication and
 * relays its bytes to [target], whatever destination the client names, so that a `MockWebServer`
 * at [target] records the request a SOCKS route delivers. It answers every greeting with the
 * no-authentication method and every request as a `CONNECT`, whatever the client asks for.
 */
internal class Socks5Relay(
    private val target: InetSocketAddress,
) : Closeable {
    private val server = ServerSocket(0, 0, InetAddress.getLoopbackAddress())

    /** The address a client reaches this proxy at. */
    val address: InetSocketAddress = InetSocketAddress(server.inetAddress, server.localPort)

    init {
        thread(isDaemon = true, name = "socks5-relay-accept") {
            while (!server.isClosed) {
                val client =
                    try {
                        server.accept()
                    } catch (ignored: IOException) {
                        // close() ended the accept loop.
                        break
                    }
                try {
                    relay(client)
                } catch (ignored: IOException) {
                    // A handshake the client abandoned leaves nothing to relay.
                    client.close()
                }
            }
        }
    }

    private fun relay(client: Socket) {
        val input = DataInputStream(client.getInputStream())
        val output = client.getOutputStream()
        // Greeting: VER, NMETHODS, METHODS. Choose "no authentication required".
        input.readUnsignedByte()
        input.readFully(ByteArray(input.readUnsignedByte()))
        output.write(byteArrayOf(SOCKS_VERSION, NO_AUTHENTICATION))
        // Request: VER, CMD, RSV, then the destination (ATYP, address, port), which goes unused.
        repeat(3) { input.readUnsignedByte() }
        when (input.readUnsignedByte()) {
            ATYP_IPV4 -> input.readFully(ByteArray(4))
            ATYP_DOMAIN -> input.readFully(ByteArray(input.readUnsignedByte()))
            else -> input.readFully(ByteArray(16))
        }
        input.readUnsignedShort()
        val upstream = Socket(target.address, target.port)
        // Reply: VER, REP "succeeded", RSV, and a bound address of 0.0.0.0:0.
        output.write(byteArrayOf(SOCKS_VERSION, 0, 0, 1, 0, 0, 0, 0, 0, 0))
        output.flush()
        pump(input, upstream.getOutputStream(), upstream)
        pump(upstream.getInputStream(), output, client)
    }

    /** Copies [from] to [to] on a thread of its own, closing [sink] once either side ends. */
    private fun pump(
        from: InputStream,
        to: OutputStream,
        sink: Socket,
    ) {
        thread(isDaemon = true, name = "socks5-relay-pump") {
            try {
                from.copyTo(to)
            } catch (ignored: IOException) {
                // The other side closed its socket.
            } finally {
                sink.close()
            }
        }
    }

    override fun close() {
        server.close()
    }

    private companion object {
        const val SOCKS_VERSION: Byte = 5
        const val NO_AUTHENTICATION: Byte = 0
        const val ATYP_IPV4 = 1
        const val ATYP_DOMAIN = 3
    }
}
