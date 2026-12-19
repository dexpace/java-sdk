/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

@file:JvmName("Closeables")

package org.dexpace.sdk.core.internal

import org.dexpace.sdk.core.InternalDexpaceApi

/**
 * Best-effort close that swallows any failure. Use on a discard path — where the value is already
 * being dropped (a computed result that lost a completion race, a response being released before a
 * retry), so a failure to close it has nothing actionable to surface. Null-safe.
 *
 * This is the shared silent-drop helper; call sites that need to *log* a dropped close error, or to
 * attach it as suppressed onto a primary throwable, deliberately keep their own local variant.
 *
 * Internal SDK API (`org.dexpace.sdk.core.internal`): subject to change or removal without notice
 * for both Kotlin and Java callers.
 */
@InternalDexpaceApi
public fun closeQuietly(closeable: AutoCloseable?) {
    if (closeable == null) {
        return
    }
    try {
        closeable.close()
    } catch (_: Throwable) {
        // Intentionally ignored: the value is already being discarded.
    }
}
