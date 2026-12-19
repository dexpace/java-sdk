/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.transport.okhttp

import okhttp3.OkHttpClient

/**
 * The [OkHttpClient] [transport] calls through. The transport stores it in a `private val client`
 * field, so reflection is the only way to observe it without changing the public API. A rename of
 * that field fails every test that calls this until it is made here too.
 */
internal fun underlyingClient(transport: OkHttpTransport): OkHttpClient {
    val field = OkHttpTransport::class.java.getDeclaredField("client")
    field.isAccessible = true
    return field.get(transport) as OkHttpClient
}
