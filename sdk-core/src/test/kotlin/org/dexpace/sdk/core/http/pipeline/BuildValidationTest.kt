/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline

import org.dexpace.sdk.core.instrumentation.ClientLogger
import org.dexpace.sdk.core.testing.FakeHttpTransport
import org.dexpace.sdk.core.testing.RecordingSlf4jLogger
import org.slf4j.event.Level
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BuildValidationTest {
    @Test
    fun `SemVer parser accepts valid versions and rejects malformed strings`() {
        val valid =
            listOf(
                "0.0.0",
                "0.0.1-alpha.1",
                "0.0.1",
                "0.0.2",
                "1.2.3-0.3.7",
                "1.2.3-x.7.z.92",
                "1.2.3-x-y-z.--",
                "1.0.0-01a",
                "1.0.0+20130313144700",
                "1.0.0-beta+exp.sha.5114f85",
                "1.0.0+21AF26D3----117B344092BD",
                "999999999999999999999.0.0",
            )
        for (v in valid) {
            assertNotNull(SemVer.parseOrNull(v), "Expected valid SemVer: '$v'")
        }

        val invalid =
            listOf(
                "",
                " ",
                "1",
                "1.0",
                "1.x",
                "1.0.0.0",
                "v1.0.0",
                " 1.0.0",
                "1.0.0 ",
                "01.0.0",
                "1.01.0",
                "1.0.01",
                "1.0.0-",
                "1.0.0+",
                "1.0.0-01",
                "1.0.0-alpha..1",
                "1.0.0-.alpha",
                "1.0.0-alpha.",
                "1.0.0+build..1",
                "1.0.0+build+extra",
                "1.0.0-alpha_1",
                "1.0.0+build_1",
                "-1.0.0",
            )
        for (v in invalid) {
            assertNull(SemVer.parseOrNull(v), "Expected malformed SemVer to be rejected: '$v'")
        }
    }

    @Test
    fun `SemVer comparator follows SemVer 2_0 precedence rules and ignores build metadata`() {
        val chain =
            listOf(
                "0.0.1-alpha.1",
                "0.0.1",
                "0.0.2",
                "0.0.10",
                "1.0.0-alpha",
                "1.0.0-alpha.1",
                "1.0.0-alpha.beta",
                "1.0.0-beta",
                "1.0.0-beta.2",
                "1.0.0-beta.11",
                "1.0.0-rc.1",
                "1.0.0",
                "2.0.0",
            ).map { SemVer.parseOrNull(it)!! }

        for (i in chain.indices) {
            assertEquals(0, chain[i].compareTo(chain[i]), "${chain[i]} must compare equal to itself")
            for (j in i + 1 until chain.size) {
                assertTrue(
                    chain[i] < chain[j],
                    "Expected ${chain[i]} < ${chain[j]}",
                )
                assertTrue(
                    chain[j] > chain[i],
                    "Expected ${chain[j]} > ${chain[i]}",
                )
            }
        }

        // Numeric pre-release identifier < non-numeric identifier
        val numPre = SemVer.parseOrNull("1.0.0-1")!!
        val alphaPre = SemVer.parseOrNull("1.0.0-alpha")!!
        assertTrue(numPre < alphaPre, "Numeric pre-release identifier must rank below alphanumeric")

        // Build metadata is ignored for precedence and equality
        val b1 = SemVer.parseOrNull("1.0.0+build.1")!!
        val b2 = SemVer.parseOrNull("1.0.0+build.2")!!
        val plain = SemVer.parseOrNull("1.0.0")!!
        assertEquals(0, b1.compareTo(b2))
        assertEquals(0, b1.compareTo(plain))
        assertEquals(b1, b2)
        assertEquals(b1.hashCode(), b2.hashCode())
    }

    @Test
    fun `minSdkVersion against unknown SDK version logs one WARN naming the plugin and succeeds`() {
        val fakeSlf4j = RecordingSlf4jLogger("test.pipeline.build", threshold = Level.TRACE)
        val plugin =
            object : HttpPlugin {
                override val id: String = "acme.needsSdk"
                override val minSdkVersion: String = "99.0.0"

                override fun install(builder: HttpPipeline.Builder) {
                    // no-op
                }
            }
        val pipeline =
            HttpPipeline.builder(FakeHttpTransport())
                .install(plugin)
                // SdkInfo's fallback when no jar manifest names the version, passed directly so the
                // case does not depend on which classpath entry loaded SdkInfo.
                .buildWithVersion("unknown", logger = ClientLogger.forTesting(fakeSlf4j))
        assertTrue(pipeline.describe().contains("acme.needsSdk"))

        val warnings = fakeSlf4j.records.filter { it.level == Level.WARN }
        assertEquals(1, warnings.size, "Expected exactly one WARN record, got: ${fakeSlf4j.records}")
        val warning = warnings.single()
        assertTrue(
            warning.message.orEmpty().contains("acme.needsSdk") ||
                warning.keyValues.any { it.key == "plugin.id" && it.value == "acme.needsSdk" },
            "Warning must name plugin id: $warning",
        )
    }

    @Test
    fun `minSdkVersion evaluates by SemVer precedence so pre-release fails release requirement`() {
        val pluginRequiringRelease =
            object : HttpPlugin {
                override val id: String = "acme.releaseOnly"
                override val minSdkVersion: String = "0.0.1"

                override fun install(builder: HttpPipeline.Builder) {
                    // no-op
                }
            }

        // 0.0.1-alpha.1 < 0.0.1 in SemVer (even though string order ranks "0.0.1-alpha.1" > "0.0.1")
        val ex =
            assertFailsWith<IllegalStateException> {
                HttpPipeline.builder(FakeHttpTransport())
                    .install(pluginRequiringRelease)
                    .buildWithVersion("0.0.1-alpha.1", logger = null)
            }
        assertTrue(ex.message!!.contains("acme.releaseOnly"), "Expected plugin id in error:\n${ex.message}")
        assertTrue(ex.message!!.contains("0.0.1"), "Expected required version in error:\n${ex.message}")
        assertTrue(ex.message!!.contains("0.0.1-alpha.1"), "Expected running version in error:\n${ex.message}")

        // Equal version succeeds
        HttpPipeline.builder(FakeHttpTransport())
            .install(pluginRequiringRelease)
            .buildWithVersion("0.0.1", logger = null)

        // Newer patch (multi-digit) succeeds against older single-digit patch
        val pluginRequiringPatch2 =
            object : HttpPlugin {
                override val id: String = "acme.patch2"
                override val minSdkVersion: String = "0.0.2"

                override fun install(builder: HttpPipeline.Builder) {
                    // no-op
                }
            }
        HttpPipeline.builder(FakeHttpTransport())
            .install(pluginRequiringPatch2)
            .buildWithVersion("0.0.10", logger = null)

        // Build metadata ignored when comparing versions
        val pluginWithBuildMeta =
            object : HttpPlugin {
                override val id: String = "acme.buildMeta"
                override val minSdkVersion: String = "1.0.0+meta.1"

                override fun install(builder: HttpPipeline.Builder) {
                    // no-op
                }
            }
        HttpPipeline.builder(FakeHttpTransport())
            .install(pluginWithBuildMeta)
            .buildWithVersion("1.0.0+meta.99", logger = null)
    }

    @Test
    fun `malformed minSdkVersion fails build even when running SDK version is unknown`() {
        val badPlugin =
            object : HttpPlugin {
                override val id: String = "acme.malformedSdk"
                override val minSdkVersion: String = "1.x"

                override fun install(builder: HttpPipeline.Builder) {
                    // no-op
                }
            }
        val ex =
            assertFailsWith<IllegalStateException> {
                HttpPipeline.builder(FakeHttpTransport()).install(badPlugin).build()
            }
        assertTrue(ex.message!!.contains("acme.malformedSdk"))
        assertTrue(ex.message!!.contains("1.x"))
    }

    @Test
    fun `self-requiring plugin fails build as a requiredPlugins cycle`() {
        val selfReq =
            object : HttpPlugin {
                override val id: String = "acme.self"
                override val requiredPlugins: Set<String> = setOf("acme.self")

                override fun install(builder: HttpPipeline.Builder) {
                    // no-op
                }
            }
        val ex =
            assertFailsWith<IllegalStateException> {
                HttpPipeline.builder(FakeHttpTransport()).install(selfReq).build()
            }
        assertTrue(ex.message!!.contains("requiredPlugins cycle"))
        assertTrue(ex.message!!.contains("acme.self"))
    }

    @Test
    fun `build collects all six problem kinds together, sorts them one per line, and throws once`() {
        val missingReq =
            object : HttpPlugin {
                override val id: String = "acme.missingConsumer"
                override val requiredPlugins: Set<String> = setOf("acme.notInstalled")

                override fun install(builder: HttpPipeline.Builder) {
                    // no-op
                }
            }
        val reqCycleA =
            object : HttpPlugin {
                override val id: String = "acme.reqA"
                override val requiredPlugins: Set<String> = setOf("acme.reqB")

                override fun install(builder: HttpPipeline.Builder) {
                    // no-op
                }
            }
        val reqCycleB =
            object : HttpPlugin {
                override val id: String = "acme.reqB"
                override val requiredPlugins: Set<String> = setOf("acme.reqA")

                override fun install(builder: HttpPipeline.Builder) {
                    // no-op
                }
            }
        val ordCycleA =
            object : HttpPlugin {
                override val id: String = "acme.ordA"

                override fun install(builder: HttpPipeline.Builder) {
                    builder.onRequest(Position.CALL, Order.after("acme.ordB")) { req, _ -> req }
                }
            }
        val ordCycleB =
            object : HttpPlugin {
                override val id: String = "acme.ordB"

                override fun install(builder: HttpPipeline.Builder) {
                    builder.onRequest(Position.CALL, Order.after("acme.ordA")) { req, _ -> req }
                }
            }
        val tooOldSdk =
            object : HttpPlugin {
                override val id: String = "acme.tooOld"
                override val minSdkVersion: String = "2.0.0"

                override fun install(builder: HttpPipeline.Builder) {
                    // no-op
                }
            }
        val malformedSdk =
            object : HttpPlugin {
                override val id: String = "acme.badVer"
                override val minSdkVersion: String = "1.x"

                override fun install(builder: HttpPipeline.Builder) {
                    // no-op
                }
            }
        val reservedId =
            object : HttpPlugin {
                override val id: String = "dexpace.spoofed"

                override fun install(builder: HttpPipeline.Builder) {
                    // no-op
                }
            }

        val ex =
            assertFailsWith<IllegalStateException> {
                HttpPipeline.builder(FakeHttpTransport())
                    .install(reservedId)
                    .install(malformedSdk)
                    .install(tooOldSdk)
                    .install(ordCycleA)
                    .install(ordCycleB)
                    .install(reqCycleA)
                    .install(reqCycleB)
                    .install(missingReq)
                    .buildWithVersion("0.0.1-alpha.1", logger = null)
            }

        val lines = ex.message!!.lines()
        assertEquals("Invalid HttpPipeline configuration:", lines.first())
        val problemLines = lines.drop(1)
        assertEquals(6, problemLines.size, "Expected all 6 problems reported together:\n${ex.message}")
        assertEquals(problemLines.sorted(), problemLines, "Problems must be sorted deterministically:\n${ex.message}")

        assertTrue(problemLines.any { it.contains("acme.notInstalled") && it.contains("acme.missingConsumer") })
        assertTrue(
            problemLines.any {
                it.contains("Ordering cycle") && it.contains("acme.ordA") && it.contains("acme.ordB")
            },
        )
        assertTrue(
            problemLines.any {
                it.contains("requiredPlugins cycle") && it.contains("acme.reqA") && it.contains("acme.reqB")
            },
        )
        assertTrue(
            problemLines.any {
                it.contains("acme.tooOld") && it.contains("2.0.0") && it.contains("0.0.1-alpha.1")
            },
        )
        assertTrue(problemLines.any { it.contains("acme.badVer") && it.contains("1.x") })
        assertTrue(problemLines.any { it.contains("dexpace.spoofed") && it.contains("reserved") })
    }

    @Test
    fun `mutating HttpPlugin requiredPlugins set after build does not alter built pipeline`() {
        val mutableReqs = mutableSetOf("acme.dep")
        val dep =
            object : HttpPlugin {
                override val id: String = "acme.dep"

                override fun install(builder: HttpPipeline.Builder) = Unit
            }
        val consumer =
            object : HttpPlugin {
                override val id: String = "acme.consumer"
                override val requiredPlugins: Set<String> = mutableReqs

                override fun install(builder: HttpPipeline.Builder) = Unit
            }
        val pipeline =
            HttpPipeline.builder(FakeHttpTransport())
                .install(dep)
                .install(consumer)
                .build()
        val before = pipeline.describe()
        mutableReqs.add("acme.nonexistent")
        assertEquals(before, pipeline.describe())
    }
}
