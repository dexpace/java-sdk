/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.consumer.transportokhttp

import okhttp3.OkHttpClient
import org.dexpace.sdk.core.client.HttpTransport
import org.dexpace.sdk.transport.okhttp.OkHttpTransport

/** Consumer compile probe for `:sdk-transport-okhttp` (`api(sdk-core)`, `api(okhttp)`). */
public object TransportOkHttpConsumerProbe {
    public fun compileCheck(): HttpTransport {
        val client = OkHttpClient()
        return OkHttpTransport.create(client)
    }
}
