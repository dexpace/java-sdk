/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.common

import org.dexpace.sdk.core.internal.immutableMap
import java.nio.charset.Charset
import java.util.Locale
import java.util.Objects

// Public API surface — not every accessor/mutator on this class is referenced within this module; SDK consumers may use any.

/**
 * Represents a media type, as defined in the HTTP specification (RFC 9110 §8.3.1).
 *
 * Instances are immutable and constructed exclusively through [of] and [parse]; both
 * factories normalise the type, subtype, and parameter keys to lower case so that
 * value equality is case-insensitive in practice. Parameter values are
 * case-preserved — boundaries, base64 tokens, and other values must not be folded.
 *
 * Wildcards: a wildcard type is only allowed when the subtype is also a wildcard
 * (i.e. the bare accept-anything form). Half-wildcard combinations follow normal
 * validation rules.
 *
 * [type], [subtype], and every parameter name must be valid RFC 9110 `token`s (`1*tchar`),
 * parameter values must be non-empty and header-safe (printable ASCII or HTAB, matching
 * [isProhibitedInValue]), and parameter names must be unique case-insensitively. [of] rejects any
 * violation with [IllegalArgumentException] so that `parse(mt.toString()) == mt` holds for every
 * constructible [MediaType]. [parse] keeps the first occurrence of a repeated parameter (WHATWG
 * MIME Sniffing §4.4) and skips unreadable parameters instead of throwing on a server's malformed
 * `Content-Type` header; only an unreadable type or subtype fails [parse].
 *
 * @property type The primary type (e.g., "application", "text").
 * @property subtype The subtype (e.g., "json", "plain").
 * @property parameters The unmodifiable map of parameters associated with the media type (e.g., charset).
 */
@Suppress("unused")
public class MediaType private constructor(
    public val type: String,
    public val subtype: String,
    public val parameters: Map<String, String>,
) {
    /** The bare type/subtype essence, without any parameters (RFC 9110 / WHATWG MIME). */
    public val essence: String
        get() = "$type/$subtype"

    /**
     * The `charset` parameter resolved through [Charset.forName], or `null` if the parameter
     * is absent or names an unknown charset. Unknown-charset failures are swallowed
     * deliberately so callers can fall back to a default rather than wrapping every access
     * in a try/catch.
     *
     * The lookup is case-insensitive: `UTF-8`, `utf-8`, and `Utf-8` all resolve to the same
     * [Charset]. The value is lower-cased before [Charset.forName] — the JDK accepts any case,
     * but a canonical lower-case form normalises the cache key and keeps comparison and logging
     * consistent.
     */
    public val charset: Charset?
        get() =
            parameters["charset"]?.let { charsetValue ->
                try {
                    Charset.forName(charsetValue.lowercase(Locale.US))
                } catch (_: Exception) {
                    null
                }
            }

    /**
     * Checks if this media type includes [other], treating wildcards in either the type or
     * subtype position as matching anything. A wildcard-subtype receiver matches any
     * concrete subtype with the same type; the reverse is not true. Parameters are not
     * considered.
     *
     * @return `true` if this media type's pattern matches [other], `false` otherwise.
     */
    public fun includes(other: MediaType): Boolean {
        val typeMatches = type == "*" || type.equals(other.type, ignoreCase = true)
        val subtypeMatches = subtype == "*" || subtype.equals(other.subtype, ignoreCase = true)
        return typeMatches && subtypeMatches
    }

    /** Value equality over normalized [type], [subtype], and [parameters]. */
    override fun equals(other: Any?): Boolean =
        this === other ||
            (
                other is MediaType &&
                    type == other.type &&
                    subtype == other.subtype &&
                    parameters == other.parameters
            )

    /** Hash consistent with [equals]. */
    override fun hashCode(): Int = Objects.hash(type, subtype, parameters)

    /**
     * Returns the wire form: type/subtype followed by `;key=value` for each parameter.
     * Parameters are joined without spaces around the `;` separator.
     *
     * A parameter value that is a valid RFC 9110 token is emitted bare; any value that
     * contains a non-token character (whitespace, a `;`, a `=`, a `"`, etc.) is emitted as
     * a `quoted-string` with `\` and `"` backslash-escaped (RFC 9110 §5.6.4). This guarantees
     * `parse(toString(x)) == x` for every constructible [MediaType] — e.g. a multipart
     * `boundary` value such as `a;b` round-trips without corruption.
     */
    override fun toString(): String {
        val formattedParams =
            parameters.entries.joinToString(separator = ";") { (key, value) ->
                "$key=${HttpSyntax.tokenOrQuoted(value)}"
            }
        return if (formattedParams.isEmpty()) essence else "$essence;$formattedParams"
    }

    public companion object {
        // --- Common media-type shortcuts -----------------------------------------------
        // Built directly via of() so these constants are self-contained. They must NOT read
        // CommonMediaTypes, which builds its own constants through MediaType.of(...): a reference
        // in either direction forms a class-initialization cycle, and whichever class initializes
        // second would observe the other's static fields still at their default null (JLS 12.4.2),
        // permanently leaving these non-null constants null. Keeping MediaType's <clinit> free of
        // any CommonMediaTypes read breaks that cycle. Exposed as @JvmField so Java callers see a
        // plain static field (MediaType.APPLICATION_JSON) rather than a generated getter.

        /** `application/json`. */
        @JvmField public val APPLICATION_JSON: MediaType = of("application", "json")

        /** `text/plain`. */
        @JvmField public val TEXT_PLAIN: MediaType = of("text", "plain")

        /** `application/octet-stream`. */
        @JvmField public val APPLICATION_OCTET_STREAM: MediaType = of("application", "octet-stream")

        /** `application/x-www-form-urlencoded`. */
        @JvmField public val APPLICATION_FORM_URLENCODED: MediaType = of("application", "x-www-form-urlencoded")

        /** `text/html`. */
        @JvmField public val TEXT_HTML: MediaType = of("text", "html")

        /** `application/xml`. */
        @JvmField public val APPLICATION_XML: MediaType = of("application", "xml")

        // -------------------------------------------------------------------------------

        /**
         * Constructs a [MediaType] from explicit parts. [type], [subtype], and every parameter key
         * must be valid RFC 9110 tokens (`1*tchar`), a wildcard [type] is only permitted when
         * [subtype] is also a wildcard, parameter names must be unique case-insensitively, and
         * every parameter value must be non-empty and free of prohibited control characters or
         * non-ASCII bytes.
         *
         * @throws IllegalArgumentException if validation fails.
         */
        @JvmStatic
        @JvmOverloads
        public fun of(
            type: String,
            subtype: String,
            parameters: Map<String, String> = emptyMap(),
        ): MediaType {
            require(HttpSyntax.isToken(type)) { "Type must be a valid RFC 9110 token: \"$type\"" }
            require(HttpSyntax.isToken(subtype)) { "Subtype must be a valid RFC 9110 token: \"$subtype\"" }
            require(type != "*" || subtype == "*") {
                "Invalid media type format: type=$type, subtype=$subtype"
            }

            val normalized =
                if (parameters.isEmpty()) {
                    emptyMap()
                } else {
                    val copy = LinkedHashMap<String, String>(parameters.size)
                    for ((rawKey, value) in parameters) {
                        require(HttpSyntax.isToken(rawKey)) {
                            "Media type parameter name must be a valid RFC 9110 token: \"$rawKey\""
                        }
                        require(value.isNotEmpty()) {
                            "Media type parameter value must not be empty: \"$rawKey\""
                        }
                        require(value.none { isProhibitedInValue(it.code) }) {
                            "Media type parameter must not contain control characters or non-ASCII bytes: \"$rawKey\""
                        }
                        val key = rawKey.lowercase(Locale.US)
                        require(copy.putIfAbsent(key, value) == null) {
                            "Duplicate media type parameter (case-insensitive): \"$rawKey\""
                        }
                    }
                    immutableMap(copy)
                }

            return MediaType(
                type = type.lowercase(Locale.US),
                subtype = subtype.lowercase(Locale.US),
                parameters = normalized,
            )
        }

        /**
         * Parses a media type string into a [MediaType].
         *
         * Keeps the first value for any repeated parameter name (WHATWG MIME Sniffing §4.4) and
         * skips unreadable parameters (missing `=`, empty name or value, non-token name, or
         * header-unsafe value). Only an unreadable or missing type/subtype throws.
         *
         * @param mediaType the wire-form value (e.g. `application/json;charset=utf-8`).
         * @throws IllegalArgumentException if the media type's type or subtype cannot be parsed.
         */
        @JvmStatic
        public fun parse(mediaType: String): MediaType {
            require(mediaType.isNotBlank()) { "Media type must not be blank" }

            // Split into MIME type and optional parameters. The split must respect
            // quoted-strings: a parameter value such as `boundary="a;b"` carries a `;`
            // that is NOT a parameter separator, so a naive `split(";")` would corrupt it.
            val segments = HttpSyntax.split(mediaType, ';')
            val mimeString = segments.first().trim()

            // Parse type and subtype
            val slashIndex = mimeString.indexOf('/')
            require(slashIndex > 0 && slashIndex != mimeString.length - 1) {
                "Invalid media type format: $mediaType"
            }
            val type = mimeString.substring(0, slashIndex)
            val subtype = mimeString.substring(slashIndex + 1)
            require(HttpSyntax.isToken(type) && HttpSyntax.isToken(subtype) && (type != "*" || subtype == "*")) {
                "Invalid media type format: $mediaType"
            }

            if (segments.size == 1) {
                return of(type, subtype)
            }

            val parametersMap = LinkedHashMap<String, String>(segments.size - 1)
            for (i in 1 until segments.size) {
                parseParameter(segments[i], parametersMap)
            }

            return of(type, subtype, parametersMap)
        }

        private fun parseParameter(
            rawSegment: String,
            out: MutableMap<String, String>,
        ) {
            val parameter = rawSegment.trim()
            val equalsIndex = parameter.indexOf('=')
            if (equalsIndex <= 0) return
            val key = parameter.substring(0, equalsIndex).trim()
            val rawValue = parameter.substring(equalsIndex + 1).trim()
            if (!HttpSyntax.isToken(key) || rawValue.isEmpty()) return
            val value = HttpSyntax.unquote(rawValue)
            if (value.isEmpty() || value.any { isProhibitedInValue(it.code) }) return
            out.putIfAbsent(key.lowercase(Locale.US), value)
        }
    }
}
