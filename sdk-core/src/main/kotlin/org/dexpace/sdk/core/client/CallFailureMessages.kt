/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.client

/** The message of the error a call fails with when its call deadline passes; names the option that sets it. */
internal const val CALL_DEADLINE_EXCEEDED: String = "Call deadline exceeded (RequestOptions.timeout)"

/** The message of the error an attempt fails with when its attempt deadline passes; names the option that sets it. */
internal const val ATTEMPT_DEADLINE_EXCEEDED: String = "Attempt deadline exceeded (RequestOptions.attemptTimeout)"

/** The message of the error a cancelled call fails with, whether its future or its caller's interrupt cancelled it. */
internal const val CALL_CANCELLED: String = "Call cancelled"

/** The message of the error a call fails with when its thread is interrupted outside a cancellation. */
internal const val CALL_INTERRUPTED: String = "Call interrupted"
