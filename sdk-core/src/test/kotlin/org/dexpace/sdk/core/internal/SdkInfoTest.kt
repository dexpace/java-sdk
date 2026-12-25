/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.internal

import java.net.URLClassLoader
import java.nio.file.Files
import java.util.jar.Attributes
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import java.util.jar.Manifest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SdkInfoTest {
    @Test
    fun `javaVersion is non-empty`() {
        // System.getProperty("java.version") is guaranteed by the JVM spec; the SdkInfo
        // fallback of "unknown" only fires on a stripped-down JVM that disables it.
        assertTrue(SdkInfo.javaVersion.isNotEmpty(), "javaVersion must not be empty")
    }

    @Test
    fun `javaVendor is non-empty`() {
        assertTrue(SdkInfo.javaVendor.isNotEmpty(), "javaVendor must not be empty")
    }

    @Test
    fun `osName is non-empty`() {
        assertTrue(SdkInfo.osName.isNotEmpty(), "osName must not be empty")
    }

    @Test
    fun `sdkVersion is non-empty`() {
        // Resolves to either the JAR manifest's Implementation-Version (in a published
        // build) or the "unknown" fallback (in the local class-files test run). Either
        // way it must never be blank — downstream `joinToString(" ")` relies on this.
        assertTrue(SdkInfo.sdkVersion.isNotEmpty(), "sdkVersion must not be empty")
    }

    @Test
    fun `sdkVersion is read from the SDK's own manifest and never from an application's`() {
        assertEquals("1.2.3", sdkVersionInJar(title = "sdk-core", version = "1.2.3"))
        // A shaded jar: the SDK's classes under the application's manifest (PLUG-8, CFG-36).
        assertEquals("unknown", sdkVersionInJar(title = "billing-service", version = "0.1.7"))
        assertEquals("unknown", sdkVersionInJar(title = null, version = "0.1.7"))
    }

    @Test
    fun `defaultTokens contains exactly two entries`() {
        val tokens = SdkInfo.defaultTokens()
        assertEquals(2, tokens.size, "defaultTokens must produce exactly [dexpace-sdk/x, jvm/y]; got $tokens")
    }

    @Test
    fun `defaultTokens first entry uses the dexpace-sdk prefix`() {
        val tokens = SdkInfo.defaultTokens()
        assertTrue(
            tokens[0].startsWith("dexpace-sdk/"),
            "first default token must start with `dexpace-sdk/`, got ${tokens[0]}",
        )
    }

    @Test
    fun `defaultTokens second entry uses the jvm prefix`() {
        val tokens = SdkInfo.defaultTokens()
        assertTrue(
            tokens[1].startsWith("jvm/"),
            "second default token must start with `jvm/`, got ${tokens[1]}",
        )
    }

    @Test
    fun `defaultTokens encodes the resolved sdkVersion and javaVersion`() {
        val tokens = SdkInfo.defaultTokens()
        assertEquals("dexpace-sdk/${SdkInfo.sdkVersion}", tokens[0])
        assertEquals("jvm/${SdkInfo.javaVersion}", tokens[1])
    }

    /** What [SdkInfo.sdkVersion] reads when the class comes from a jar with this manifest title and version. */
    private fun sdkVersionInJar(
        title: String?,
        version: String,
    ): String {
        val manifest = Manifest()
        manifest.mainAttributes[Attributes.Name.MANIFEST_VERSION] = "1.0"
        title?.let { manifest.mainAttributes[Attributes.Name.IMPLEMENTATION_TITLE] = it }
        manifest.mainAttributes[Attributes.Name.IMPLEMENTATION_VERSION] = version
        val type = SdkInfo::class.java
        val jar = Files.createTempFile("sdk-info", ".jar")
        try {
            JarOutputStream(Files.newOutputStream(jar), manifest).use { out ->
                out.putNextEntry(JarEntry(type.name.replace('.', '/') + ".class"))
                checkNotNull(type.getResourceAsStream("SdkInfo.class")).use { it.copyTo(out) }
            }
            // No parent, so that the class and its package come from this jar and not from the test's class path.
            val kotlinStdlib = KotlinVersion::class.java.protectionDomain.codeSource.location
            return URLClassLoader(arrayOf(jar.toUri().toURL(), kotlinStdlib), null).use { loader ->
                val isolated = loader.loadClass(type.name)
                isolated.getMethod("getSdkVersion").invoke(isolated.getField("INSTANCE").get(null)) as String
            }
        } finally {
            Files.delete(jar)
        }
    }
}
