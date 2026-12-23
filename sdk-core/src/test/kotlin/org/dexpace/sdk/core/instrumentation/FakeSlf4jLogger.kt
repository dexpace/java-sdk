/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.instrumentation

import org.slf4j.event.Level

internal class FakeSlf4jLogger(
    loggerName: String = "fake",
    threshold: Level = Level.TRACE,
) : org.dexpace.sdk.core.testing.FakeSlf4jLogger(loggerName, threshold) {
    typealias Recorded = org.dexpace.sdk.core.testing.FakeSlf4jLogger.Recorded
    typealias PlainMessage = org.dexpace.sdk.core.testing.FakeSlf4jLogger.PlainMessage
}
