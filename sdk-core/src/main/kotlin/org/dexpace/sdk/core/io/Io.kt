/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.io

import org.dexpace.sdk.core.InternalDexpaceApi
import java.util.concurrent.atomic.AtomicReference

/**
 * Holds the [IoProvider] used by the SDK's I/O layer (CD-3, `SEAM-5`, `IO-31`..`IO-33`, `IO-39`).
 *
 * By default [provider] returns the core's built-in standard-library provider and never fails.
 * Applications that prefer another provider (for example `OkioIoProvider`) install it once at
 * startup via [installProvider]:
 *
 * ```
 * Io.installProvider(OkioIoProvider)
 * ```
 *
 * ## Thread-safety
 *
 * All reads and installs operate lock-free on a single [AtomicReference]. [installProvider] is
 * idempotent for the same instance and rejects installing a different provider while one is
 * already installed.
 */
public object Io {
    private val installed = AtomicReference<IoProvider?>(null)

    /** The installed [IoProvider], or the built-in provider when none was installed. Never throws. */
    @get:JvmStatic
    public val provider: IoProvider
        get() = installed.get() ?: JdkIoProvider

    /**
     * Installs [provider] as the global I/O provider.
     *
     * Idempotent when called with the same instance — re-installing the exact provider that is
     * already installed is a no-op. Installing a different [IoProvider] when one is already
     * installed throws [IllegalStateException]; use `org.dexpace.sdk.core.testing.withIoProvider`
     * from `sdk-plugin-testing` for scoped overrides in tests.
     *
     * Installing a provider still succeeds after the built-in default was already returned from
     * [Io.provider] (`IO-33`).
     */
    @JvmStatic
    public fun installProvider(provider: IoProvider) {
        while (true) {
            val existing = installed.get()
            if (existing === provider) return
            if (existing == null) {
                if (installed.compareAndSet(null, provider)) return
                continue
            }
            val existingName = existing::class.qualifiedName ?: existing::class
            val providerName = provider::class.qualifiedName ?: provider::class
            error(
                "An IoProvider ($existingName) is already installed; refusing to overwrite with a different " +
                    "provider ($providerName). Use withIoProvider { ... } from org.dexpace.sdk.core.testing " +
                    "for scoped overrides.",
            )
        }
    }

    /**
     * Swaps the installed provider without checking for conflicts. Intended as an internal seam
     * for `org.dexpace.sdk.core.testing.withIoProvider`; not part of the public API.
     */
    @InternalDexpaceApi
    public fun swapProvider(provider: IoProvider?): IoProvider? = installed.getAndSet(provider)
}
