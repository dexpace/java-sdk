/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

@file:JvmName("SseResponses")

package org.dexpace.sdk.core.internal

import org.dexpace.sdk.core.InternalDexpaceApi
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.sse.EventStream

/**
 * Aborts the exchange behind [response] for a helper whose caller stopped waiting while another thread
 * reads the body: that read fails, and the thread it ran on closes [response], whose buffer no other
 * thread may touch meanwhile (IO-37). Does nothing once [response] is closed.
 *
 * Internal SDK API (`org.dexpace.sdk.core.internal`): subject to change or removal without notice
 * for both Kotlin and Java callers.
 */
@InternalDexpaceApi
public fun abortExchange(response: Response): Unit = response.fireAbortHandle()

/**
 * Whether [stream]'s next event is already parsed, so that pulling it reads nothing and may run on any
 * thread, once the pull before it has returned.
 *
 * Internal SDK API (`org.dexpace.sdk.core.internal`): subject to change or removal without notice
 * for both Kotlin and Java callers.
 */
@InternalDexpaceApi
public fun hasBufferedEvent(stream: EventStream<*>): Boolean = stream.hasBufferedEvent
