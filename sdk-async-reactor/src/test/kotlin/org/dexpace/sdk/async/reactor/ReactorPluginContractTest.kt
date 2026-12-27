/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.async.reactor

import org.dexpace.sdk.core.http.pipeline.HttpPlugin
import org.dexpace.sdk.core.http.pipeline.plugins.UserAgent
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.io.okio.OkioIoProvider
import org.dexpace.sdk.plugin.testing.CallDriver
import org.dexpace.sdk.plugin.testing.HttpPluginContract
import org.junit.jupiter.api.BeforeEach
import java.util.concurrent.CompletableFuture

/**
 * Runs the full [HttpPluginContract] suite with the Reactor [sendMono] route added (§6.12, §6.15).
 */
class ReactorPluginContractTest : HttpPluginContract() {
    private val subject = UserAgent.builder().build()

    @BeforeEach
    fun setUp() {
        Io.installProvider(OkioIoProvider)
    }

    override fun plugin(): HttpPlugin = subject

    override fun callDrivers(): Map<String, CallDriver> =
        mapOf(
            "reactor" to
                CallDriver { pipeline, request, options ->
                    @Suppress("UNCHECKED_CAST")
                    pipeline.sendMono(request, options).toFuture() as CompletableFuture<Response>
                },
        )
}
