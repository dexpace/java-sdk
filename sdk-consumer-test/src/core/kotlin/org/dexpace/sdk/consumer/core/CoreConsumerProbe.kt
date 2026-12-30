/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.consumer.core

import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.instrumentation.ClientLogger
import org.slf4j.Logger
import org.slf4j.LoggerFactory

/** Consumer compile probe for `:sdk-core` (`api(libs.slf4j.api)`). */
public object CoreConsumerProbe {
    public fun compileCheck(): Pair<Logger, Request> {
        val slf4j: Logger = LoggerFactory.getLogger("consumer")
        val clientLogger = ClientLogger("consumer")
        clientLogger.isEnabled(org.dexpace.sdk.core.instrumentation.LogLevel.INFO)
        val request = Request.get("https://example.com")
        return slf4j to request
    }
}
