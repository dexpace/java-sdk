/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline

import org.dexpace.sdk.core.http.pipeline.plugins.Auth
import org.dexpace.sdk.core.http.pipeline.plugins.DateHeader
import org.dexpace.sdk.core.http.pipeline.plugins.Decompression
import org.dexpace.sdk.core.http.pipeline.plugins.HttpErrorMapping
import org.dexpace.sdk.core.http.pipeline.plugins.Idempotency
import org.dexpace.sdk.core.http.pipeline.plugins.Logging
import org.dexpace.sdk.core.http.pipeline.plugins.Monitor
import org.dexpace.sdk.core.http.pipeline.plugins.RateLimit
import org.dexpace.sdk.core.http.pipeline.plugins.Redirect
import org.dexpace.sdk.core.http.pipeline.plugins.Retry
import org.dexpace.sdk.core.http.pipeline.plugins.Tracing
import org.dexpace.sdk.core.http.pipeline.plugins.UserAgent

/**
 * Composable extension unit installed into an [HttpPipeline] via [HttpPipeline.Builder.install]
 * (SD-35, SD-36, PLUG-1, PLUG-13, PLUG-14).
 *
 * A plugin identifies itself with a stable reverse-DNS [id] (for example `"com.acme.trace"`),
 * optionally declares a [version], other plugin ids in [requiredPlugins], and a minimum SDK version
 * [minSdkVersion] evaluated by Semantic Versioning 2.0 precedence. Ids beginning with `"dexpace."`
 * are reserved for the SDK's own built-in plugin classes (PLUG-15).
 *
 * ## Install scope and lifecycle
 * [install] is invoked during [HttpPipeline.Builder.build] in `requiredPlugins`-topological order
 * (Kahn's algorithm breaking ties by lowest entry position) and receives a dedicated per-install
 * scope [HttpPipeline.Builder], never the application's builder (PLUG-17). Only methods that
 * observe or narrow (such as `onRequest`, `onResponse`, `onFailure`, and `intercept`) are permitted
 * on that scope, and only until [install] returns; application-only methods always throw
 * [IllegalStateException], and every method on a retained scope throws [IllegalStateException]
 * after [install] returns.
 *
 * Derived pipelines created with [HttpPipeline.newBuilder] share plugin instances and re-run
 * [install] with a fresh scope on each [HttpPipeline.Builder.build] (PIPE-49).
 *
 * ## Thread-safety
 * Plugin instances are shared across concurrent calls and derived pipelines (XCUT-11). Per-call
 * mutable state MUST live on [org.dexpace.sdk.core.client.Call] or handler call stacks rather than
 * on the plugin instance, and any shared mutable state MUST use non-pinning synchronization
 * primitives (such as `java.util.concurrent` types or `ReentrantLock`, never `synchronized`).
 *
 * ## Forward compatibility
 * Future additive capabilities — dependency version ranges, conflict declarations, user ordering
 * overrides, and plugin-owned lifecycle/background tasks — are intentionally deferred and tracked
 * in #567; any future members added to this interface will carry default implementations so
 * existing Kotlin and Java implementers remain source- and binary-compatible (PLUG-13).
 */
public interface HttpPlugin {
    /**
     * Stable reverse-DNS identifier for this plugin.
     *
     * Installing a second plugin with the same [id] replaces the existing entry in place,
     * preserving its entry position (PLUG-1). The `"dexpace."` prefix is reserved for SDK
     * built-in plugin classes (PLUG-15).
     */
    public val id: String

    /** Optional human-readable version string included in [HttpPipeline.describe]. */
    public val version: String?
        get() = null

    /**
     * Plugin ids that MUST also be installed on the builder before [HttpPipeline.Builder.build]
     * succeeds (PLUG-7). Required plugins are never auto-installed; their [install] methods run
     * before this plugin's [install].
     */
    public val requiredPlugins: Set<String>
        get() = emptySet()

    /**
     * Optional minimum running SDK version required by this plugin, expressed as a Semantic
     * Versioning 2.0 string (for example `"0.1.0"` or `"1.0.0-rc.1"`) and compared by SemVer 2.0
     * precedence (PLUG-8).
     */
    public val minSdkVersion: String?
        get() = null

    /**
     * Registers this plugin's hooks and interceptors on the per-install scope [builder].
     *
     * Must not retain [builder] past return or invoke application-only methods on it (PLUG-17).
     */
    public fun install(builder: HttpPipeline.Builder)
}

/** Reserved plugin id prefix restricted to SDK built-in plugin classes (SD-36, PLUG-15). */
internal const val RESERVED_PLUGIN_ID_PREFIX: String = "dexpace."

/**
 * Exact set of SDK built-in plugin classes permitted to claim a `dexpace.` plugin id (SD-36,
 * PLUG-15). Checked by exact `Class` identity during [HttpPipeline.Builder.build].
 */
@get:JvmSynthetic
internal val builtInPluginClasses: Set<Class<*>> =
    setOf(
        Auth::class.java,
        DateHeader::class.java,
        Decompression::class.java,
        HttpErrorMapping::class.java,
        Idempotency::class.java,
        Logging::class.java,
        Monitor::class.java,
        RateLimit::class.java,
        Redirect::class.java,
        Retry::class.java,
        Tracing::class.java,
        UserAgent::class.java,
    )
