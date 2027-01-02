/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.consumer.iookio3

import org.dexpace.sdk.core.io.Buffer
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.core.io.IoProvider
import org.dexpace.sdk.io.okio.OkioIoProvider

/** Consumer compile probe for `:sdk-io-okio3` (`api(project(":sdk-core"))`). */
public object IoOkio3ConsumerProbe {
    public fun compileCheck(): Buffer {
        Io.installProvider(OkioIoProvider)
        val provider: IoProvider = OkioIoProvider
        return provider.buffer()
    }
}
