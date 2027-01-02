/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.serde

import org.dexpace.sdk.core.errors.SdkException

/**
 * Stable SDK-owned failure type for the [Serde] SPI, extending [SdkException].
 *
 * The serde abstraction is format-agnostic: callers code against [Serde] without knowing whether
 * the bytes on the wire are turned into objects by Jackson, Gson, or a hand-rolled codec. If an
 * adapter let its underlying library's exception escape (Jackson's `com.fasterxml.jackson.*`, say),
 * every consumer's `catch` clause would have to name that library — re-coupling the SDK to an
 * implementation detail the SPI exists to hide, and breaking any caller the day the backing library
 * changes.
 *
 * `SerdeException` closes that seam: adapters catch their own library's failures and rethrow as a
 * `SerdeException` (or one of its subtypes), always chaining the original as [cause] so the
 * underlying diagnostic is never lost. Consumers catch a single, stable SDK type under
 * [SdkException].
 *
 * The class is `open` so adapters and service-client codegen can introduce more specific subtypes;
 * [SerializationException] and [DeserializationException] cover the write and read directions out
 * of the box.
 */
public open class SerdeException
    @JvmOverloads
    constructor(
        message: String? = null,
        cause: Throwable? = null,
    ) : SdkException(message, cause, mayHaveReachedServer = true)

/**
 * A [SerdeException] raised while **encoding** a value to the wire format — for example an object
 * graph the backing codec cannot represent (a reference cycle, an unmapped type). See
 * [SerdeException] for the `message`/`cause` contract.
 */
public open class SerializationException
    @JvmOverloads
    constructor(
        message: String? = null,
        cause: Throwable? = null,
    ) : SerdeException(message, cause)

/**
 * A [SerdeException] raised while **decoding** wire bytes / strings / streams into a typed value —
 * for example a malformed document or a payload whose shape does not match the target type. See
 * [SerdeException] for the `message`/`cause` contract.
 */
public open class DeserializationException
    @JvmOverloads
    constructor(
        message: String? = null,
        cause: Throwable? = null,
    ) : SerdeException(message, cause)
