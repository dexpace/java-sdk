/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package io.netty.util.concurrent

import java.util.concurrent.Executor

/**
 * Test-only stub matching Netty's `EventExecutorGroup` class name so `sdk-core` tests can verify
 * SD-53's `ClassValue`-based event-loop rejection without adding Netty to `sdk-core`.
 */
interface EventExecutorGroup : Executor
