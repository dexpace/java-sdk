/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.internal

import org.dexpace.sdk.core.InternalDexpaceApi
import org.dexpace.sdk.core.SdkBuilder

/**
 * Asserts that a required builder field [value] has been set, returning it non-null.
 *
 * Builders that materialize an immutable value in [SdkBuilder.build] use this to validate
 * mandatory inputs in one uniform place. When [value] is `null` it throws
 * [IllegalStateException] with the message `"<name> is required"`, where [name] is the
 * caller-supplied field name (typically the builder property, e.g. `"method"`); when
 * [value] is present it is returned as a non-null reference so the result can be assigned
 * directly:
 *
 * ```
 * override fun build(): Request =
 *     Request(
 *         method = checkRequired("method", method),
 *         url = checkRequired("url", url),
 *         // ...
 *     )
 * ```
 *
 * Replacing the ad-hoc `checkNotNull(field) { "Field is required." }` calls scattered
 * across builders with this helper keeps the missing-field diagnostics identical, which
 * matters most once builders are emitted by codegen. It stays `public` in the internal tier, rather
 * than Kotlin `internal`, for those generated builders in other modules.
 *
 * Internal SDK API (`org.dexpace.sdk.core.internal`): subject to change or removal without notice
 * for both Kotlin and Java callers.
 *
 * @return [value], guaranteed non-null.
 * @throws IllegalStateException If [value] is `null`.
 */
@InternalDexpaceApi
public fun <T : Any> checkRequired(
    name: String,
    value: T?,
): T = checkNotNull(value) { "$name is required" }
