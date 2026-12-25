/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.internal

/**
 * Static descriptor of the running SDK build and host JVM environment, used to construct the
 * default identity tokens emitted by
 * [org.dexpace.sdk.core.http.pipeline.plugins.UserAgent] (e.g. `dexpace-sdk/<ver>`,
 * `jvm/<javaver>`).
 *
 * ## Resolution
 *
 * - [sdkVersion] is read from the JAR manifest's `Implementation-Version` attribute
 *   (i.e. [Package.getImplementationVersion]). The build stamps this attribute into every
 *   module's Jar manifest from the project version, so a JAR-packaged SDK resolves a concrete
 *   version. It counts only beside the `Implementation-Title` stamped with it: a shaded or shrunk
 *   jar has the application's manifest, whose version is not the SDK's (PLUG-8). There, and when
 *   the SDK is loaded from classes-on-disk (e.g. during local unit tests where there is no
 *   enclosing JAR), it falls back to `"unknown"`. The fallback is intentional: identity tokens
 *   must always render a non-blank value so that downstream `joinToString(" ")` cannot produce a
 *   malformed `User-Agent`.
 * - [javaVersion], [javaVendor], [osName] are read from `System.getProperty(...)`. The
 *   same `"unknown"` fallback applies if a property is unset (uncommon but possible in
 *   stripped-down embedded JVMs).
 *
 * ## Thread-safety
 *
 * All members are immutable, evaluated once at class-init time. Safe to share.
 */
internal object SdkInfo {
    /**
     * The SDK's `Implementation-Version` as embedded in its own JAR manifest, or `"unknown"`
     * when running without that manifest (e.g. local unit tests, or an application's shaded jar).
     */
    public val sdkVersion: String =
        SdkInfo::class.java.`package`
            ?.takeIf { it.implementationTitle == IMPLEMENTATION_TITLE }
            ?.implementationVersion
            ?: UNKNOWN

    /**
     * Value of the `java.version` system property, or `"unknown"` if the property is not
     * set.
     */
    public val javaVersion: String = System.getProperty("java.version") ?: UNKNOWN

    /**
     * Value of the `java.vendor` system property, or `"unknown"` if the property is not
     * set.
     */
    public val javaVendor: String = System.getProperty("java.vendor") ?: UNKNOWN

    /**
     * Value of the `os.name` system property, or `"unknown"` if the property is not set.
     */
    public val osName: String = System.getProperty("os.name") ?: UNKNOWN

    /**
     * Returns the default ordered token list used by
     * [org.dexpace.sdk.core.http.pipeline.plugins.UserAgent]'s builder when no tokens are
     * supplied explicitly: `["dexpace-sdk/<sdkVersion>", "jvm/<javaVersion>"]`.
     *
     * Transport adapters and applications can append additional tokens
     * (e.g. `okhttp/5.0.0`) via the plugin's builder.
     */
    public fun defaultTokens(): List<String> =
        listOf(
            "dexpace-sdk/$sdkVersion",
            "jvm/$javaVersion",
        )

    internal const val UNKNOWN: String = "unknown"

    /** The `Implementation-Title` the root build script stamps into `sdk-core`'s Jar manifest. */
    private const val IMPLEMENTATION_TITLE: String = "sdk-core"
}
