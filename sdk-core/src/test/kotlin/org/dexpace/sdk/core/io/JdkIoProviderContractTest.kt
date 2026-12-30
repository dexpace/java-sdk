/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.io

import org.dexpace.sdk.plugin.testing.IoProviderContract

/** Runs the shared [IoProviderContract] suite against the built-in [JdkIoProvider]. */
class JdkIoProviderContractTest : IoProviderContract() {
    override fun provider(): IoProvider = JdkIoProvider
}
