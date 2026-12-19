/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core

/**
 * Marks declarations in `org.dexpace.sdk.core.internal` that are `public` only so sibling SDK
 * modules (such as transport and async adapters) can share them across module boundaries.
 *
 * Declarations annotated with `@InternalDexpaceApi` are excluded from the SDK's binary
 * compatibility snapshots and may change or be removed in any release without notice. External
 * consumers should not opt in to this annotation or depend on anything under
 * `org.dexpace.sdk.core.internal`.
 *
 * **Note for Java callers:** Java compilers ignore Kotlin's `@RequiresOptIn` markers, so `javac`
 * will not reject references to `org.dexpace.sdk.core.internal`. Treat the `.internal` package
 * name and each type's documentation as the same no-compatibility-guarantee boundary.
 */
@RequiresOptIn(
    level = RequiresOptIn.Level.ERROR,
    message = "Internal dexpace SDK API; subject to breaking changes or removal without notice.",
)
@Retention(AnnotationRetention.BINARY)
@Target(
    AnnotationTarget.CLASS,
    AnnotationTarget.FUNCTION,
    AnnotationTarget.PROPERTY,
    AnnotationTarget.CONSTRUCTOR,
    AnnotationTarget.TYPEALIAS,
)
public annotation class InternalDexpaceApi
