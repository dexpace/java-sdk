/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

pluginManagement {
    // `build-logic` is an included build that compiles this repository's convention plugins.
    // Putting `includeBuild` here (rather than at the top level) lets modules apply those
    // plugins by id from their own `plugins {}` block — e.g. `id("dexpace.published-module")`.
    includeBuild("build-logic")
}

plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

rootProject.name = "java-sdk"

// gradle/libs.versions.toml is the single source of truth for dependency and plugin coordinates.
// Gradle auto-discovers this file — no explicit `versionCatalogs { create("libs") { from(...) } }`
// call is needed and would cause a "too many import invocation" error.

include("sdk-core")
include("sdk-io-okio3")
include("sdk-async-coroutines")
include("sdk-async-reactor")
include("sdk-async-netty")
include("sdk-transport-okhttp")
include("sdk-transport-jdkhttp")
include("sdk-serde-jackson")

// Maven BOM constraining every published library module to one aligned version (#457).
include("sdk-bom")

// Published Java 8 conformance kit (HttpTransportContract, HttpPluginContract, PluginHarness,
// IoProviderContract, SerdeContract), included in publication, binary-compatibility snapshots,
// and the root Kover aggregate (SD-76, SD-77, #455, #547).
include("sdk-plugin-testing")

// Unpublished OpenTelemetry tracer bridge (SD-102). Targets Java 8; excluded from publication
// and binary-compatibility snapshots pending OpenTelemetry publication and support policy (#213),
// included in the root Kover aggregate.
include("sdk-instrumentation-otel")

// Test-only, unpublished: runs R8 against a consumer of the SDK to verify the toolkit survives
// downstream shrinking with its shipped consumer keep-rules. Kept out of the kover aggregate and
// the binary-compatibility snapshot (see root build.gradle.kts).
include("sdk-shrink-test")

// Runnable end-to-end usage sample: an `application`-plugin module that wires an IoProvider,
// a transport, a serde, and a full HTTP pipeline against an embedded server. Unpublished,
// excluded from the binary-compatibility and coverage gates (see root build.gradle.kts).
include("sdk-example")

// Unpublished JMH benchmarks and per-call allocation gate for sdk-core call paths. Kept out of
// the kover aggregate and the binary-compatibility snapshot (see root build.gradle.kts).
include("sdk-benchmarks")

// Test-only, unpublished: compiles one isolated source set per published module with that module as
// its sole dependency so missing `api(...)` declarations fail the build (#273, NFR-21).
include("sdk-consumer-test")
