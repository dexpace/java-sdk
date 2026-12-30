/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.consumer.transportjdkhttp

import org.dexpace.sdk.core.client.HttpTransport
import org.dexpace.sdk.transport.jdkhttp.JdkHttpTransport
import java.net.http.HttpClient

/** Consumer compile probe for `:sdk-transport-jdkhttp` (`api(sdk-core)`). */
public object TransportJdkHttpConsumerProbe {
    public fun compileCheck(): HttpTransport {
        val client = HttpClient.newHttpClient()
        return JdkHttpTransport.create(client)
    }
}
