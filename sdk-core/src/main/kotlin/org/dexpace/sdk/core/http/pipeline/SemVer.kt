/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline

import java.util.Objects

/**
 * Strict Semantic Versioning 2.0.0 parser and precedence comparator used to evaluate
 * [HttpPlugin.requiresSdk] (SD-39, PLUG-8).
 *
 * Implements SemVer 2.0.0 grammar and §11 precedence rules:
 * - Core `<major>.<minor>.<patch>` are non-negative integers without leading zeros.
 * - Optional `-<pre-release>` dot-separated identifiers (`[0-9A-Za-z-]+`, numeric identifiers
 *   without leading zeros) always rank below the corresponding release (`0.0.1-alpha.1 < 0.0.1`).
 * - Optional `+<build-metadata>` dot-separated identifiers (`[0-9A-Za-z-]+`) are validated for
 *   syntax and ignored when determining precedence or equality.
 */
internal class SemVer private constructor(
    private val major: String,
    private val minor: String,
    private val patch: String,
    private val preRelease: List<PreReleaseIdentifier>,
    private val raw: String,
) : Comparable<SemVer> {
    override fun compareTo(other: SemVer): Int {
        val majorCmp = compareNumeric(major, other.major)
        if (majorCmp != 0) {
            return majorCmp
        }
        val minorCmp = compareNumeric(minor, other.minor)
        if (minorCmp != 0) {
            return minorCmp
        }
        val patchCmp = compareNumeric(patch, other.patch)
        if (patchCmp != 0) {
            return patchCmp
        }
        return comparePreRelease(preRelease, other.preRelease)
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) {
            return true
        }
        if (other !is SemVer) {
            return false
        }
        return major == other.major &&
            minor == other.minor &&
            patch == other.patch &&
            preRelease == other.preRelease
    }

    override fun hashCode(): Int = Objects.hash(major, minor, patch, preRelease)

    override fun toString(): String = raw

    private class PreReleaseIdentifier(
        val value: String,
        val isNumeric: Boolean,
    ) : Comparable<PreReleaseIdentifier> {
        override fun compareTo(other: PreReleaseIdentifier): Int =
            when {
                isNumeric && other.isNumeric -> compareNumeric(value, other.value)
                isNumeric -> -1
                other.isNumeric -> 1
                else -> value.compareTo(other.value)
            }

        override fun equals(other: Any?): Boolean {
            if (this === other) {
                return true
            }
            if (other !is PreReleaseIdentifier) {
                return false
            }
            return isNumeric == other.isNumeric && value == other.value
        }

        override fun hashCode(): Int = Objects.hash(value, isNumeric)
    }

    internal companion object {
        private const val CORE_PART_COUNT: Int = 3

        /**
         * Parses [input] as a strict SemVer 2.0.0 version string, returning `null` if [input] is
         * malformed.
         */
        internal fun parseOrNull(input: String): SemVer? {
            val beforeBuild = stripAndValidateBuildMetadata(input) ?: return null
            val dashIdx = beforeBuild.indexOf('-')
            val corePart: String
            val preReleaseList: List<PreReleaseIdentifier>
            if (dashIdx >= 0) {
                corePart = beforeBuild.substring(0, dashIdx)
                preReleaseList = parsePreRelease(beforeBuild.substring(dashIdx + 1)) ?: return null
            } else {
                corePart = beforeBuild
                preReleaseList = emptyList()
            }

            val coreParts = corePart.split('.')
            if (coreParts.size != CORE_PART_COUNT || !coreParts.all(::isValidNumericIdentifier)) {
                return null
            }
            return SemVer(
                major = coreParts[0],
                minor = coreParts[1],
                patch = coreParts[2],
                preRelease = preReleaseList,
                raw = input,
            )
        }

        private fun stripAndValidateBuildMetadata(input: String): String? {
            if (input.isEmpty()) {
                return null
            }
            val plusIdx = input.indexOf('+')
            if (plusIdx < 0) {
                return input
            }
            val buildMeta = input.substring(plusIdx + 1)
            return if (isValidBuildMetadata(buildMeta)) input.substring(0, plusIdx) else null
        }

        private fun parsePreRelease(rawPre: String): List<PreReleaseIdentifier>? {
            if (rawPre.isEmpty()) {
                return null
            }
            val parts = rawPre.split('.')
            val result = ArrayList<PreReleaseIdentifier>(parts.size)
            for (part in parts) {
                if (part.isEmpty() || !isIdentifierChars(part)) {
                    return null
                }
                val allDigits = part.all { it in '0'..'9' }
                if (allDigits && part.length > 1 && part[0] == '0') {
                    return null
                }
                result.add(PreReleaseIdentifier(part, allDigits))
            }
            return result
        }

        private fun isValidBuildMetadata(rawBuild: String): Boolean {
            if (rawBuild.isEmpty()) {
                return false
            }
            return rawBuild.split('.').all { it.isNotEmpty() && isIdentifierChars(it) }
        }

        private fun isValidNumericIdentifier(part: String): Boolean =
            part.isNotEmpty() &&
                part.all { it in '0'..'9' } &&
                (part.length == 1 || part[0] != '0')

        private fun isIdentifierChars(part: String): Boolean =
            part.all { ch -> ch in '0'..'9' || ch in 'A'..'Z' || ch in 'a'..'z' || ch == '-' }

        private fun compareNumeric(
            a: String,
            b: String,
        ): Int {
            val lenCmp = a.length.compareTo(b.length)
            return if (lenCmp != 0) lenCmp else a.compareTo(b)
        }

        private fun comparePreRelease(
            a: List<PreReleaseIdentifier>,
            b: List<PreReleaseIdentifier>,
        ): Int =
            when {
                a.isEmpty() && b.isEmpty() -> 0
                a.isEmpty() -> 1
                b.isEmpty() -> -1
                else -> compareNonEmptyPreRelease(a, b)
            }

        private fun compareNonEmptyPreRelease(
            a: List<PreReleaseIdentifier>,
            b: List<PreReleaseIdentifier>,
        ): Int {
            val minSize = minOf(a.size, b.size)
            for (i in 0 until minSize) {
                val cmp = a[i].compareTo(b[i])
                if (cmp != 0) {
                    return cmp
                }
            }
            return a.size.compareTo(b.size)
        }
    }
}
