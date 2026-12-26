/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package reactor.core.scheduler

/**
 * Test-only stub matching Reactor's `NonBlocking` thread marker interface so `sdk-core` tests can
 * verify SD-53's `ClassValue`-based non-blocking thread rejection without adding Reactor to `sdk-core`.
 */
interface NonBlocking
