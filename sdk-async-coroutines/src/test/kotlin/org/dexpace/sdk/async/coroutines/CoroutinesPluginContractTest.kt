/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.async.coroutines

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.future.future
import org.dexpace.sdk.core.http.pipeline.HttpPlugin
import org.dexpace.sdk.core.http.pipeline.plugins.UserAgent
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.io.okio.OkioIoProvider
import org.dexpace.sdk.plugin.testing.CallDriver
import org.dexpace.sdk.plugin.testing.HttpPluginContract
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach

/**
 * Runs the full [HttpPluginContract] suite with the coroutines [sendAwait] route added (§6.12, §6.15).
 */
class CoroutinesPluginContractTest : HttpPluginContract() {
    private val subject = UserAgent.builder().build()
    private var scope: CoroutineScope? = null

    @BeforeEach
    fun setUp() {
        Io.installProvider(OkioIoProvider)
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    }

    @AfterEach
    fun tearDown() {
        scope?.cancel()
        scope = null
    }

    override fun plugin(): HttpPlugin = subject

    override fun callDrivers(): Map<String, CallDriver> =
        mapOf(
            "coroutines" to
                CallDriver { pipeline, request, options ->
                    val activeScope = checkNotNull(scope) { "CoroutineScope not initialized" }
                    activeScope.future(start = CoroutineStart.UNDISPATCHED) {
                        pipeline.sendAwait(request, options)
                    }
                },
        )
}
