/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.auth

import org.dexpace.sdk.core.http.common.HttpSyntax
import org.dexpace.sdk.core.http.common.isProhibitedInValue
import org.dexpace.sdk.core.http.pipeline.Origin
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.internal.UrlResolver
import java.net.URL
import java.nio.charset.Charset
import java.security.MessageDigest
import java.security.NoSuchAlgorithmException
import java.security.SecureRandom
import java.text.Normalizer
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * A validated, usable RFC 7616 Digest challenge (AUTH-15, AUTH-16, AUTH-21).
 */
internal class DigestChallenge(
    val realm: String,
    val nonce: String,
    val opaque: String?,
    val algorithm: DigestAlgorithm,
    val qopAuth: Boolean,
    val charset: Charset,
    val userhash: Boolean,
) {
    sealed class ParseResult {
        class Usable(
            val challenge: DigestChallenge,
            val isStale: Boolean,
        ) : ParseResult()

        class Unusable(val reason: String) : ParseResult()
    }

    companion object {
        private const val MAX_CHALLENGE_FIELD_BYTES = 4096

        /**
         * Validates a parsed `Digest` [challenge] against RFC 7616 and [username]/[password]
         * encoding requirements. Unusable challenges are never admitted into [DigestSessions].
         */
        @Suppress("ReturnCount")
        fun parse(
            challenge: AuthChallenge,
            username: String,
            password: String,
        ): ParseResult {
            val params = challenge.parameters
            val realm = params["realm"] ?: return ParseResult.Unusable("missing_realm")
            val nonce = params["nonce"] ?: return ParseResult.Unusable("missing_nonce")
            val opaque = params["opaque"]

            if (!areFieldsHeaderSafe(realm, nonce, opaque)) {
                return ParseResult.Unusable("invalid_header_characters")
            }

            val combinedLength = realm.length + nonce.length + (opaque?.length ?: 0)
            if (combinedLength > MAX_CHALLENGE_FIELD_BYTES) {
                return ParseResult.Unusable("challenge_too_large")
            }

            val qopAuth =
                parseQopAuth(params["qop"])
                    ?: return ParseResult.Unusable("unsupported_qop")

            val rawAlgorithm = params["algorithm"]
            val algorithm =
                if (rawAlgorithm == null) {
                    DigestAlgorithm.MD5
                } else {
                    DigestAlgorithm.parse(rawAlgorithm)
                        ?: return ParseResult.Unusable("unsupported_algorithm")
                }

            if (algorithm.isSessionVariant && !qopAuth) {
                return ParseResult.Unusable("session_algorithm_requires_qop")
            }

            val charset =
                if (params["charset"].equals("UTF-8", ignoreCase = true)) {
                    Charsets.UTF_8
                } else {
                    Charsets.ISO_8859_1
                }
            if (charset == Charsets.ISO_8859_1 &&
                (!canEncodeIso88591(username) || !canEncodeIso88591(password))
            ) {
                return ParseResult.Unusable("credentials_not_iso_8859_1")
            }

            val userhash = params["userhash"].equals("true", ignoreCase = true)
            val isStale = params["stale"].equals("true", ignoreCase = true)
            return ParseResult.Usable(
                challenge =
                    DigestChallenge(
                        realm = realm,
                        nonce = nonce,
                        opaque = opaque,
                        algorithm = algorithm,
                        qopAuth = qopAuth,
                        charset = charset,
                        userhash = userhash,
                    ),
                isStale = isStale,
            )
        }

        /**
         * Returns `false` for absent `qop` (legacy RFC 2069), `true` when `qop` offers `"auth"`,
         * or `null` when `qop` is present without `"auth"` (e.g. `auth-int` only).
         */
        private fun parseQopAuth(rawQop: String?): Boolean? {
            if (rawQop == null) return false
            val offersAuth = rawQop.split(',').any { it.trim().equals("auth", ignoreCase = true) }
            return if (offersAuth) true else null
        }

        private fun areFieldsHeaderSafe(
            realm: String,
            nonce: String,
            opaque: String?,
        ): Boolean =
            !hasProhibitedChar(realm) &&
                !hasProhibitedChar(nonce) &&
                (opaque == null || !hasProhibitedChar(opaque))

        private fun hasProhibitedChar(value: String): Boolean {
            for (i in 0 until value.length) {
                if (isProhibitedInValue(value[i].code)) return true
            }
            return false
        }

        private fun canEncodeIso88591(value: String): Boolean = Charsets.ISO_8859_1.newEncoder().canEncode(value)
    }
}

/**
 * Active Digest session for one server nonce on an origin.
 *
 * Holds the session's fixed 128-bit client nonce ([cnonce]), its shared atomic request counter
 * ([counter]), and precomputed [ha1] (and optional [userhashValue]). When the same server nonce is
 * re-offered (for instance under another realm on the same origin), [renewedBy] shares the same
 * [counter] instance and [cnonce] while deriving [ha1] afresh from the new challenge.
 */
internal class DigestSession private constructor(
    val challenge: DigestChallenge,
    val cnonce: String,
    private val counter: AtomicLong,
    val ha1: String,
    val hashUsername: String,
    val userhashValue: String?,
) {
    val nonce: String
        get() = challenge.nonce

    fun nextCount(): Long = counter.incrementAndGet()

    fun renewedBy(
        newChallenge: DigestChallenge,
        username: String,
        password: String,
    ): DigestSession = build(newChallenge, username, password, cnonce, counter)

    /**
     * Computes and formats the `Authorization: Digest …` header value for [method] and canonical
     * [digestUri] (RFC 7616 §3.4, AUTH-17, AUTH-18, AUTH-22).
     */
    fun buildAuthorizationHeader(
        method: Method,
        digestUri: String,
    ): String {
        val ha2 = digestHash(challenge.algorithm, "${method.name}:$digestUri", challenge.charset)
        val nc: String?
        val response: String
        if (challenge.qopAuth) {
            nc = nextCount().toInt().toHexString()
            response =
                digestHash(
                    challenge.algorithm,
                    "$ha1:${challenge.nonce}:$nc:$cnonce:auth:$ha2",
                    challenge.charset,
                )
        } else {
            nc = null
            response = digestHash(challenge.algorithm, "$ha1:${challenge.nonce}:$ha2", challenge.charset)
        }

        return buildString(AUTH_HEADER_INITIAL_CAP) {
            append("Digest ")
            if (userhashValue != null) {
                append("username=").append(HttpSyntax.quote(userhashValue))
            } else if (isAsciiHeaderSafe(hashUsername)) {
                append("username=").append(HttpSyntax.quote(hashUsername))
            } else {
                append("username*=UTF-8''").append(encodeRfc8187(hashUsername))
            }
            append(", realm=").append(HttpSyntax.quote(challenge.realm))
            append(", nonce=").append(HttpSyntax.quote(challenge.nonce))
            append(", uri=").append(HttpSyntax.quote(digestUri))
            if (nc != null) {
                append(", qop=auth")
                append(", nc=").append(nc)
                append(", cnonce=").append(HttpSyntax.quote(cnonce))
            }
            append(", response=").append(HttpSyntax.quote(response))
            append(", algorithm=").append(challenge.algorithm.wireName)
            val opaque = challenge.opaque
            if (opaque != null) {
                append(", opaque=").append(HttpSyntax.quote(opaque))
            }
            if (challenge.userhash) {
                append(", userhash=true")
            }
        }
    }

    companion object {
        private const val CNONCE_BYTES = 16
        private const val AUTH_HEADER_INITIAL_CAP = 256
        private val SECURE_RANDOM = SecureRandom()

        fun create(
            challenge: DigestChallenge,
            username: String,
            password: String,
        ): DigestSession {
            val bytes = ByteArray(CNONCE_BYTES)
            SECURE_RANDOM.nextBytes(bytes)
            return build(challenge, username, password, bytes.toHexString(), AtomicLong(0L))
        }

        private fun build(
            challenge: DigestChallenge,
            username: String,
            password: String,
            cnonce: String,
            counter: AtomicLong,
        ): DigestSession {
            val normalizedUser =
                if (challenge.charset == Charsets.UTF_8) {
                    Normalizer.normalize(username, Normalizer.Form.NFC)
                } else {
                    username
                }
            val normalizedPass =
                if (challenge.charset == Charsets.UTF_8) {
                    Normalizer.normalize(password, Normalizer.Form.NFC)
                } else {
                    password
                }
            val baseHa1 =
                digestHash(
                    challenge.algorithm,
                    "$normalizedUser:${challenge.realm}:$normalizedPass",
                    challenge.charset,
                )
            val ha1 =
                if (challenge.algorithm.isSessionVariant) {
                    digestHash(challenge.algorithm, "$baseHa1:${challenge.nonce}:$cnonce", challenge.charset)
                } else {
                    baseHa1
                }
            val userhashValue =
                if (challenge.userhash) {
                    digestHash(challenge.algorithm, "$normalizedUser:${challenge.realm}", challenge.charset)
                } else {
                    null
                }
            return DigestSession(
                challenge = challenge,
                cnonce = cnonce,
                counter = counter,
                ha1 = ha1,
                hashUsername = normalizedUser,
                userhashValue = userhashValue,
            )
        }

        private fun isAsciiHeaderSafe(value: String): Boolean {
            for (i in 0 until value.length) {
                if (isProhibitedInValue(value[i].code)) return false
            }
            return true
        }
    }
}

/**
 * Per-origin LRU store of active Digest sessions, accepted realms, and last warning keys
 * (AUTH-18, AUTH-19, AUTH-47).
 *
 * Keyed by [Origin] (capped at [MAX_ORIGINS] origins, each retaining up to [MAX_SESSIONS_PER_ORIGIN]
 * newest sessions) so traffic to foreign origins cannot evict an active origin's nonce counter.
 */
internal class DigestSessions {
    private val lock = ReentrantLock()
    private val byOrigin = LruMap<Origin, ArrayDeque<DigestSession>>(MAX_ORIGINS)
    private val acceptedRealms = LruMap<Origin, LruMap<String, Boolean>>(MAX_ORIGINS)
    private val lastWarnByOrigin = LruMap<Origin, String>(MAX_ORIGINS)

    fun current(origin: Origin): DigestSession? = lock.withLock { byOrigin[origin]?.firstOrNull() }

    fun accept(
        origin: Origin,
        challenge: DigestChallenge,
        username: String,
        password: String,
    ): DigestSession =
        lock.withLock {
            val sessions = byOrigin.getOrPut(origin) { ArrayDeque() }
            val known = sessions.firstOrNull { it.nonce == challenge.nonce }?.also { sessions.remove(it) }
            val session =
                known?.renewedBy(challenge, username, password)
                    ?: DigestSession.create(challenge, username, password)
            sessions.addFirst(session)
            if (sessions.size > MAX_SESSIONS_PER_ORIGIN) {
                sessions.removeLast()
            }
            session
        }

    fun isRealmAccepted(
        origin: Origin,
        realm: String,
    ): Boolean = lock.withLock { acceptedRealms[origin]?.containsKey(realm) == true }

    fun markRealmAccepted(
        origin: Origin,
        realm: String,
    ) {
        lock.withLock {
            val realms = acceptedRealms.getOrPut(origin) { LruMap(MAX_REALMS_PER_ORIGIN) }
            realms[realm] = true
        }
    }

    fun unmarkRealmAccepted(
        origin: Origin,
        realm: String,
    ) {
        lock.withLock {
            acceptedRealms[origin]?.remove(realm)
        }
    }

    /**
     * Returns `true` when [reasonKey] differs from the last logged failure for [origin] (and
     * records it), allowing callers to log at WARN on change and DEBUG on repeat.
     */
    fun shouldWarn(
        origin: Origin,
        reasonKey: String,
    ): Boolean =
        lock.withLock {
            val previous = lastWarnByOrigin[origin]
            if (previous == reasonKey) {
                false
            } else {
                lastWarnByOrigin[origin] = reasonKey
                true
            }
        }

    companion object {
        const val MAX_ORIGINS: Int = 256
        const val MAX_SESSIONS_PER_ORIGIN: Int = 16
        const val MAX_REALMS_PER_ORIGIN: Int = 16
    }
}

private class LruMap<K, V>(
    private val maxEntries: Int,
) : LinkedHashMap<K, V>(INITIAL_CAPACITY, LOAD_FACTOR, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, V>): Boolean = size > maxEntries

    private companion object {
        private const val INITIAL_CAPACITY = 16
        private const val LOAD_FACTOR = 0.75f
    }
}

/** Computes a lowercase hex digest of [input] encoded in [charset] using [algorithm]. */
@JvmSynthetic
internal fun digestHash(
    algorithm: DigestAlgorithm,
    input: String,
    charset: Charset,
): String {
    val md =
        try {
            MessageDigest.getInstance(algorithm.jcaAlgorithm)
        } catch (e: NoSuchAlgorithmException) {
            throw IllegalStateException(
                "Digest algorithm '${algorithm.jcaAlgorithm}' is not available on this JVM",
                e,
            )
        }
    return md.digest(input.toByteArray(charset)).toHexString()
}

/**
 * Rewrites [url] to the canonical wire spelling that both OkHttp and `java.net.http` transmit
 * unchanged, and returns `(canonicalUrl, digestUri)` where `digestUri` is the exact request-target
 * to sign in the Digest `uri` parameter (AUTH-22):
 * - Code points above U+007E are UTF-8 percent-encoded in uppercase hex.
 * - Single quotes (`'`) in the query are encoded as `%27`.
 * - Path dot segments (counting `%2e`/`%2E` as `.`) are resolved via [UrlResolver.removeDotSegments].
 * - An empty query (`?`) is dropped.
 */
@JvmSynthetic
internal fun canonicalizeForDigest(url: URL): Pair<URL, String> {
    val encodedPath = percentEncodeForDigest(url.path.ifEmpty { "/" }, encodeSingleQuote = false)
    val canonicalPath = resolveDotSegmentsCountingEncoded(encodedPath)
    val rawQuery = url.query?.takeIf { it.isNotEmpty() }
    val canonicalQuery = rawQuery?.let { percentEncodeForDigest(it, encodeSingleQuote = true) }
    val digestUri = if (canonicalQuery != null) "$canonicalPath?$canonicalQuery" else canonicalPath
    val rebuilt =
        buildString {
            append(url.protocol).append("://").append(url.authority).append(canonicalPath)
            if (canonicalQuery != null) {
                append('?').append(canonicalQuery)
            }
            if (url.ref != null) {
                append('#').append(url.ref)
            }
        }
    return URL(rebuilt) to digestUri
}

private const val MAX_ASCII_PRINTABLE = 0x7E
private const val RFC8187_ATTR_SPECIALS = "!#$&+-.^_`|~"

private fun percentEncodeForDigest(
    value: String,
    encodeSingleQuote: Boolean,
): String {
    var needsChange = false
    for (i in 0 until value.length) {
        val c = value[i]
        if (c.code > MAX_ASCII_PRINTABLE || (encodeSingleQuote && c == '\'')) {
            needsChange = true
            break
        }
    }
    if (!needsChange) return value
    return buildString {
        var i = 0
        while (i < value.length) {
            val cp = value.codePointAt(i)
            val charCount = Character.charCount(cp)
            if (cp > MAX_ASCII_PRINTABLE) {
                val utf8 = value.substring(i, i + charCount).toByteArray(Charsets.UTF_8)
                for (b in utf8) {
                    append('%').append(b.toHexString(HexFormat.UpperCase))
                }
            } else if (encodeSingleQuote && cp == '\''.code) {
                append("%27")
            } else {
                append(value[i])
            }
            i += charCount
        }
    }
}

private fun resolveDotSegmentsCountingEncoded(path: String): String {
    val normalized = normalizeEncodedDotSegments(path)
    val resolved = UrlResolver.removeDotSegments(normalized)
    return resolved.ifEmpty { "/" }
}

private fun normalizeEncodedDotSegments(path: String): String {
    if (path.indexOf('%') < 0) return path
    val out = StringBuilder(path.length)
    var i = 0
    while (i < path.length) {
        val slash = path.indexOf('/', i)
        val end = if (slash < 0) path.length else slash
        val seg = path.substring(i, end)
        when {
            seg.equals("%2e", ignoreCase = true) -> out.append('.')
            seg.equals("%2e%2e", ignoreCase = true) ||
                seg.equals(".%2e", ignoreCase = true) ||
                seg.equals("%2e.", ignoreCase = true) -> out.append("..")
            else -> out.append(seg)
        }
        if (slash >= 0) {
            out.append('/')
            i = slash + 1
        } else {
            break
        }
    }
    return out.toString()
}

/** Encodes [value] per RFC 8187 §3.2.1 `value-chars` (UTF-8 octets outside `attr-char` as `%XX`). */
private fun encodeRfc8187(value: String): String {
    val bytes = value.toByteArray(Charsets.UTF_8)
    return buildString(bytes.size) {
        for (b in bytes) {
            val ch = b.toInt().toChar()
            if (b >= 0 && isRfc8187AttrChar(ch)) {
                append(ch)
            } else {
                append('%').append(b.toHexString(HexFormat.UpperCase))
            }
        }
    }
}

private fun isRfc8187AttrChar(c: Char): Boolean =
    (c in 'a'..'z') || (c in 'A'..'Z') || (c in '0'..'9') || c in RFC8187_ATTR_SPECIALS
