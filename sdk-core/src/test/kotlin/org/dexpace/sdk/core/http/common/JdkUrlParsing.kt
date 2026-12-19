/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.common

/**
 * How the running JDK's `java.net.URL` parses an authority, for the test rows whose outcome depends
 * on it. Each such row asserts the one outcome these flags select for the running JDK, so a JDK
 * that parses otherwise fails the row rather than passing it either way.
 */
internal object JdkUrlParsing {
    private val featureVersion: Int =
        System.getProperty("java.specification.version").removePrefix("1.").toInt()

    /**
     * True on JDK 8 before 8u121, whose `URLStreamHandler.parseURL` (at `jdk8u112-b15`) splits an
     * authority holding two `@` at the first one, keeping the rest, `@` included, as the host;
     * 8u121 and later JDKs read an empty host from it. Read from that source: no JDK before 8u121
     * has run these tests.
     */
    val splitsTwoAtAuthorityAtFirst: Boolean =
        featureVersion == JDK_8 && jdk8Update() < FIRST_UPDATE_READING_NO_HOST

    /**
     * True from JDK 20, whose `URL` constructors refuse user-info and host characters that earlier
     * JDKs accept there and refuse only on connect (JDK-8293590), unless `jdk.net.url.delayParsing`
     * is set empty or to `true`, which keeps the earlier behaviour. Measured on 8u514 and 11.0.33,
     * which accept, and on 21.0.13, which refuses unless that property is set.
     */
    val refusesAtConstruction: Boolean =
        featureVersion >= FIRST_FEATURE_REFUSING_AT_CONSTRUCTION && !delaysParsing()

    /**
     * Whether a JDK that [refusesAtConstruction] refuses [ch] in a URL's user-info, as 21.0.13 does
     * a C0 control, DEL, `\`, `[` and `]`.
     */
    fun refusedInUserInfo(ch: Char): Boolean = ch.code < SPACE || ch.code == DEL || ch in "\\[]"

    /**
     * Whether a JDK that [refusesAtConstruction] refuses the printable ASCII [ch], other than `:`,
     * `/`, `?`, `#` and `@`, which end or split a host, in a URL's host, as 21.0.13 does each one
     * outside letters, digits and `-._~%!$&'()*+,;=`.
     */
    fun refusedInHost(ch: Char): Boolean =
        !(ch in 'a'..'z' || ch in 'A'..'Z' || ch in '0'..'9' || ch in "-._~%!$&'()*+,;=")

    private fun jdk8Update(): Int {
        val version = System.getProperty("java.version")
        return version.substringAfter('_', missingDelimiterValue = "").takeWhile(Char::isDigit).toIntOrNull()
            ?: error("cannot read a JDK 8 update from java.version=$version")
    }

    private fun delaysParsing(): Boolean {
        val value = System.getProperty("jdk.net.url.delayParsing") ?: return false
        return value.isEmpty() || value.equals("true", ignoreCase = true)
    }

    private const val JDK_8: Int = 8
    private const val FIRST_UPDATE_READING_NO_HOST: Int = 121
    private const val FIRST_FEATURE_REFUSING_AT_CONSTRUCTION: Int = 20
    private const val SPACE: Int = 0x20
    private const val DEL: Int = 0x7F
}
