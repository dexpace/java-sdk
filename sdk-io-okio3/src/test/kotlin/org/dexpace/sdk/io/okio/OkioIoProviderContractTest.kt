/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.io.okio

import org.dexpace.sdk.core.io.IoProvider
import org.dexpace.sdk.plugin.testing.IoProviderContract

/** Runs the shared [IoProviderContract] suite against [OkioIoProvider]. */
class OkioIoProviderContractTest : IoProviderContract() {
    override fun provider(): IoProvider = OkioIoProvider
}
