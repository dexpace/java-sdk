/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.shrinktest

import org.dexpace.sdk.core.auth.SecurityRequirement
import org.dexpace.sdk.core.http.common.HttpHeaderName
import org.dexpace.sdk.core.http.pipeline.HttpPlugin
import org.dexpace.sdk.core.http.pipeline.plugins.Auth
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.io.OkioIoProvider
import org.dexpace.sdk.plugin.testing.HttpPluginContract
import org.junit.jupiter.api.BeforeEach

/** Runs [HttpPluginContract] against [SampleThirdPartyPlugin] on JDK 11. */
class SampleThirdPartyPluginContractTest : HttpPluginContract() {
    @BeforeEach
    fun setUpIo() {
        Io.installProvider(OkioIoProvider)
    }

    override fun plugin(): HttpPlugin = SampleThirdPartyPlugin()
}

/** Runs [HttpPluginContract] against [Auth] using [SampleAuthenticator] on JDK 11. */
class SampleAuthPluginContractTest : HttpPluginContract() {
    private val headerName = HttpHeaderName.fromString("X-Shrink-Contract-Token")
    private val secretToken = "contract-secret-token-value"
    private val instance =
        Auth.builder()
            .authenticator(SampleAuthenticator("sampleToken", headerName, secretToken))
            .defaultSecurity(SecurityRequirement.of("sampleToken"))
            .build()

    @BeforeEach
    fun setUpIo() {
        Io.installProvider(OkioIoProvider)
    }

    override fun plugin(): HttpPlugin = instance

    override fun secretHeaders(): Set<HttpHeaderName> = setOf(headerName)

    override fun plantedSecretValues(): Set<String> = setOf(secretToken)
}
