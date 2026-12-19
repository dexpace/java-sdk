/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.instrumentation

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.dexpace.sdk.core.http.pipeline.Origin
import org.dexpace.sdk.core.internal.UrlParts
import java.net.URI
import java.net.URL
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Generated URL corpus holding `Origin.isSameOriginOrIdentity`, `UrlParts.stripUserinfo`, and
 * `UrlRedactor` against OkHttp's `HttpUrl` and `java.net.URI` across RFC 3986 authority grammar
 * spellings and hostile classes.
 *
 * Covers assertions (a)–(d) of the URL corpus; link resolution moves from `URL(root, spelling)` to
 * the shared RFC 3986 resolver when `Redirect` lands.
 */
class UrlCorpusTest {
    private val trustRoots =
        listOf(
            URL("https://api.example/v1/items?page=1"),
            URL("http://api.example/"),
            URL("https://api.example:8443/"),
            URL("https://[::1]/"),
            URL("https://[fe80::1%25eth0]:8443/"),
            URL("https://user@api.example/"),
            URL("https://strasse.kiosk.example/"),
        )

    private val allowedParams = setOf("api-version", "secret_key")
    private val secretParams = setOf("secret_key")

    private data class CorpusEntry(
        val id: Int,
        val rawSpelling: String,
        val resolved: URL?,
        val tokens: Tokens,
    )

    private data class Tokens(
        val pass: String,
        val query: String,
        val secretParam: String,
        val semi: String,
        val frag: String,
    ) {
        fun all(): List<String> = listOf(pass, query, secretParam, semi, frag)
    }

    private class SpellingCollector(
        val scheme: String,
        val host: String,
    ) {
        val otherScheme: String = if (scheme == "https") "http" else "https"
        val defaultPort: Int = if (scheme == "https") 443 else 80
        val otherPort: Int = if (scheme == "https") 80 else 443
        val entries: MutableList<Pair<String, Tokens>> = mutableListOf()
        private var seq: Int = 0

        fun nextTokens(): Tokens {
            val n = seq++
            return Tokens(
                pass = "TOKPASS${n}Z",
                query = "TOKQRY${n}Z",
                secretParam = "TOKSEC${n}Z",
                semi = "TOKSEMI${n}Z",
                frag = "TOKFRG${n}Z",
            )
        }

        fun tail(t: Tokens): String =
            "/p/seg?api-version=1;sig=${t.semi}&q=${t.query}&secret_key=${t.secretParam}#k=${t.frag}"

        fun add(builder: (Tokens) -> String) {
            val t = nextTokens()
            entries += builder(t) to t
        }
    }

    private fun buildSpellings(root: URL): List<Pair<String, Tokens>> {
        val collector = SpellingCollector(root.protocol, root.host)
        addAuthorityCharSpellings(collector)
        addHostAndPortSpellings(collector)
        addHostileAndLookalikeSpellings(collector)
        addSpecialSpellings(collector)
        return collector.entries
    }

    private fun addAuthorityCharSpellings(c: SpellingCollector) {
        val authorityChars =
            listOf(
                "a",
                "Z",
                "0",
                "-",
                ".",
                "_",
                "~",
                "%21",
                "!",
                "$",
                "&",
                "'",
                "(",
                ")",
                "*",
                "+",
                ",",
                ";",
                "=",
                ":",
                "@",
                "%40",
            )
        for (ch in authorityChars) {
            c.add { t -> "${c.scheme}://u$ch:${t.pass}@${c.host}${c.tail(t)}" }
            c.add { t -> "${c.scheme}://u:${t.pass}@a${ch}b.example${c.tail(t)}" }
        }
    }

    private fun addHostAndPortSpellings(c: SpellingCollector) {
        val hostForms = listOf("127.0.0.1", "[::1]", "[fe80::1%25eth0]", "[v1.fe80::a+en1]", "")
        for (h in hostForms) {
            c.add { t -> "${c.scheme}://u:${t.pass}@$h${c.tail(t)}" }
        }
        val portForms =
            listOf(
                "",
                ":",
                ":${c.defaultPort}",
                ":${c.otherPort}",
                ":0${c.defaultPort}",
                ":+443",
                ":-1",
                ":9443",
                ":65536",
                ":99999",
            )
        for (p in portForms) {
            c.add { t -> "${c.scheme}://u:${t.pass}@${c.host}$p${c.tail(t)}" }
        }
    }

    private fun addHostileAndLookalikeSpellings(c: SpellingCollector) {
        val hostileChars = listOf("\\", " ", "\t", "\"", "<", ">", "^", "`", "{", "|", "}", "\u00E9")
        for (ch in hostileChars) {
            c.add { t -> "${c.scheme}://u$ch:${t.pass}@${c.host}${c.tail(t)}" }
            c.add { t -> "${c.scheme}://u:${t.pass}@a${ch}b.example${c.tail(t)}" }
            c.add { t -> "${c.scheme}://u:${t.pass}@${c.host}:8${ch}0${c.tail(t)}" }
            c.add { t -> "${c.scheme}://evil.example$ch:${t.pass}@${c.host}${c.tail(t)}" }
        }
        val lookalikes =
            buildList {
                add("\u0130bm.example")
                add("\u0131bm.example")
                add("\u017Ftrasse.kiosk.example")
                add("stra\u00DFe.kiosk.example")
                add("strasse.\u212Aiosk.example")
                // Substitute lookalike code points into the current root's host for every ASCII
                // letter they fold to (U+0130/U+0131 for 'i', U+017F for 's', U+212A for 'k',
                // U+00DF for 'ss') so assertion (a) tests them directly against their ASCII root.
                if (c.host.contains('i')) {
                    add(c.host.replaceFirst('i', '\u0130'))
                    add(c.host.replaceFirst('i', '\u0131'))
                }
                if (c.host.contains('s')) {
                    add(c.host.replaceFirst('s', '\u017F'))
                }
                if (c.host.contains('k')) {
                    add(c.host.replaceFirst('k', '\u212A'))
                }
                if (c.host.contains("ss")) {
                    add(c.host.replaceFirst("ss", "\u00DF"))
                }
            }
        for (lk in lookalikes) {
            c.add { t -> "${c.scheme}://u:${t.pass}@$lk${c.tail(t)}" }
        }
    }

    private fun addSpecialSpellings(c: SpellingCollector) {
        c.add { t -> "${c.scheme}://bob@corp.example:${t.pass}@${c.host}${c.tail(t)}" }
        c.add { t -> "${c.scheme}://bob@corp.example:${t.pass}@${c.host}:8443${c.tail(t)}" }
        c.add { t -> "${c.scheme}://u:${t.pass}@evil%40${c.host}${c.tail(t)}" }
        c.add { t -> "${c.scheme}:${c.host}${c.tail(t)}" }
        c.add { t -> "${c.scheme}:/u:${t.pass}@${c.host}${c.tail(t)}" }
        c.add { t -> "${c.scheme}:///u:${t.pass}@${c.host}${c.tail(t)}" }
        c.add { t -> "${c.scheme}://u:${t.pass}@${c.host}.${c.tail(t)}" }
        c.add { t -> "${c.scheme.uppercase()}://u:${t.pass}@${c.host.uppercase()}${c.tail(t)}" }
        c.add { t -> "${c.otherScheme}://u:${t.pass}@${c.host}${c.tail(t)}" }
        c.add { t -> "${c.scheme}://u:${t.pass}@${c.host}?@&q=${t.query}&secret_key=${t.secretParam}" }
        c.add { t -> "${c.scheme}://u:${t.pass}@${c.host}#@#k=${t.frag}" }
        c.add { t -> "//u:${t.pass}@${c.host}${c.tail(t)}" }
        c.add { t -> "///u:${t.pass}@${c.host}${c.tail(t)}" }
        c.add { t -> "/relative/path?api-version=1;sig=${t.semi}&q=${t.query}#k=${t.frag}" }
    }

    @Test
    fun `corpus holds origin, userinfo stripping, redaction, and path preservation against OkHttp and URI`() {
        var checkedResolved = 0
        var checkedSameOrigin = 0
        var checkedRedactedValues = 0
        var checkedPathPreserved = 0

        for (root in trustRoots) {
            val spellings = buildSpellings(root)
            for ((index, pair) in spellings.withIndex()) {
                val (spelling, tokens) = pair
                val resolved =
                    try {
                        URL(root, spelling)
                    } catch (_: Exception) {
                        null
                    }
                val entry = CorpusEntry(index, spelling, resolved, tokens)

                if (resolved != null) {
                    checkedResolved++
                    if (assertAssertionA(root, entry, resolved)) {
                        checkedSameOrigin++
                    }
                    assertAssertionB(entry, resolved)
                    assertAssertionCOnUrl(entry, resolved)
                    if (assertAssertionD(entry, resolved)) {
                        checkedPathPreserved++
                    }
                }

                // redactUrlValue gets the spelling as written, scheme-relative, and with scheme wss
                val variants = mutableListOf(spelling)
                val schemeIdx = spelling.indexOf("://")
                if (schemeIdx > 0) {
                    val rest = spelling.substring(schemeIdx + 3)
                    variants += "//$rest"
                    variants += "wss://$rest"
                }
                for (variant in variants) {
                    checkedRedactedValues++
                    assertAssertionCOnValue(root, variant, tokens)
                }
            }
        }

        assertTrue(checkedResolved > 200, "expected large resolved corpus, got $checkedResolved")
        assertTrue(checkedSameOrigin > 50, "expected many same-origin rows checked by (a), got $checkedSameOrigin")
        assertTrue(checkedRedactedValues > 500, "expected large redactUrlValue corpus, got $checkedRedactedValues")
        assertTrue(checkedPathPreserved > 100, "expected many OkHttp-accepted path rows, got $checkedPathPreserved")
    }

    /**
     * (a) When SD-40 calls [resolved] same-origin as [root], OkHttp (`toHttpUrlOrNull()` of
     * `toExternalForm()`) and `java.net.URI` each either refuse it or reach [root]'s scheme, host,
     * and effective port as they read [root].
     */
    private fun assertAssertionA(
        root: URL,
        entry: CorpusEntry,
        resolved: URL,
    ): Boolean {
        if (!Origin.isSameOriginOrIdentity(resolved, root)) {
            return false
        }
        val okRoot = root.toExternalForm().toHttpUrlOrNull()
        val okResolved = resolved.toExternalForm().toHttpUrlOrNull()
        if (okRoot != null && okResolved != null) {
            assertEquals(
                okRoot.scheme,
                okResolved.scheme,
                "OkHttp scheme mismatch for root=$root spelling=${entry.rawSpelling} resolved=$resolved",
            )
            assertEquals(
                okRoot.host,
                okResolved.host,
                "OkHttp host mismatch for root=$root spelling=${entry.rawSpelling} resolved=$resolved",
            )
            assertEquals(
                okRoot.port,
                okResolved.port,
                "OkHttp port mismatch for root=$root spelling=${entry.rawSpelling} resolved=$resolved",
            )
        }
        val uriRoot = parseUriOrNull(root.toExternalForm())
        val uriResolved = parseUriOrNull(resolved.toExternalForm())
        val rootHost = uriRoot?.host
        val resolvedHost = uriResolved?.host
        if (rootHost != null && resolvedHost != null) {
            assertEquals(
                uriRoot.scheme.lowercase(),
                uriResolved.scheme.lowercase(),
                "URI scheme mismatch for root=$root spelling=${entry.rawSpelling} resolved=$resolved",
            )
            assertEquals(
                rootHost.lowercase(),
                resolvedHost.lowercase(),
                "URI host mismatch for root=$root spelling=${entry.rawSpelling} resolved=$resolved",
            )
            assertEquals(
                effectiveUriPort(uriRoot),
                effectiveUriPort(uriResolved),
                "URI port mismatch for root=$root spelling=${entry.rawSpelling} resolved=$resolved",
            )
        }
        return true
    }

    private fun effectiveUriPort(uri: URI): Int =
        if (uri.port != -1) {
            uri.port
        } else {
            when (uri.scheme.lowercase()) {
                "http" -> 80
                "https" -> 443
                else -> -1
            }
        }

    /**
     * (b) When `URL` reads an authority, the row after SD-41's strip gives OkHttp an empty
     * username and password and `URI` no userinfo.
     */
    private fun assertAssertionB(
        entry: CorpusEntry,
        resolved: URL,
    ) {
        if (resolved.authority.isNullOrEmpty()) {
            return
        }
        val stripped =
            try {
                UrlParts.stripUserinfo(resolved)
            } catch (_: Exception) {
                return
            }
        val ok = stripped.toExternalForm().toHttpUrlOrNull()
        if (ok != null) {
            assertEquals(
                "",
                ok.username,
                "OkHttp read username after strip for spelling=${entry.rawSpelling} stripped=$stripped",
            )
            assertEquals(
                "",
                ok.password,
                "OkHttp read password after strip for spelling=${entry.rawSpelling} stripped=$stripped",
            )
        }
        val uri = parseUriOrNull(stripped.toExternalForm())
        if (uri != null) {
            assertNull(
                uri.rawUserInfo,
                "URI read userinfo after strip for spelling=${entry.rawSpelling} stripped=$stripped",
            )
        }
    }

    /**
     * (c) No token that OkHttp, `URI` or `URL` reads outside the path appears in `redact`'s output,
     * and `redact` never throws.
     */
    private fun assertAssertionCOnUrl(
        entry: CorpusEntry,
        resolved: URL,
    ) {
        val redacted = UrlRedactor.redact(resolved, allowedParams, secretParams)
        val exposed = tokensReadOutsidePath(resolved.toExternalForm(), resolved, entry.tokens)
        for (token in exposed) {
            assertFalse(
                redacted.contains(token),
                "UrlRedactor.redact leaked token=$token in output=$redacted for spelling=${entry.rawSpelling}",
            )
        }
    }

    /**
     * (c) For `redactUrlValue` across raw, scheme-relative, and `wss://` variants.
     */
    private fun assertAssertionCOnValue(
        root: URL,
        value: String,
        tokens: Tokens,
    ) {
        val redacted = UrlRedactor.redactUrlValue(value, allowedParams, secretParams)
        val resolved =
            try {
                URL(root, value)
            } catch (_: Exception) {
                null
            }
        val exposed =
            buildSet {
                addAll(tokensReadOutsidePath(value, resolved, tokens))
                if (resolved != null) {
                    addAll(tokensReadOutsidePath(resolved.toExternalForm(), resolved, tokens))
                }
                // For unknown schemes like wss://, swap to https:// to probe OkHttp's view of the authority/query.
                if (value.startsWith("wss://")) {
                    val asHttps = "https://" + value.removePrefix("wss://")
                    val httpsUrl =
                        try {
                            URL(asHttps)
                        } catch (_: Exception) {
                            null
                        }
                    addAll(tokensReadOutsidePath(asHttps, httpsUrl, tokens))
                }
            }
        for (token in exposed) {
            assertFalse(
                redacted.contains(token),
                "UrlRedactor.redactUrlValue leaked token=$token in output=$redacted for value=$value",
            )
        }
    }

    /**
     * (d) When `URL` reads an authority and OkHttp accepts the row, OkHttp reads the redacted text
     * as the scheme, host, port and path it reads from the row after SD-41's strip.
     */
    private fun assertAssertionD(
        entry: CorpusEntry,
        resolved: URL,
    ): Boolean {
        val okRaw = if (resolved.authority.isNullOrEmpty()) null else resolved.toExternalForm().toHttpUrlOrNull()
        val okStripped = okRaw?.let { strippedHttpUrlOrNull(resolved) } ?: return false
        val redacted = UrlRedactor.redact(resolved, allowedParams, secretParams)
        val okRedacted = redacted.toHttpUrlOrNull()
        assertNotNull(
            okRedacted,
            "OkHttp rejected redacted=$redacted (raw=$okRaw, stripped=$okStripped) for spelling=${entry.rawSpelling}",
        )
        assertEquals(okStripped.scheme, okRedacted.scheme, "scheme mismatch for ${entry.rawSpelling}: $redacted")
        assertEquals(okStripped.host, okRedacted.host, "host mismatch for ${entry.rawSpelling}: $redacted")
        assertEquals(okStripped.port, okRedacted.port, "port mismatch for ${entry.rawSpelling}: $redacted")
        assertEquals(
            okStripped.encodedPath,
            okRedacted.encodedPath,
            "path mismatch for ${entry.rawSpelling}: $redacted",
        )
        return true
    }

    private fun strippedHttpUrlOrNull(url: URL): HttpUrl? =
        try {
            UrlParts.stripUserinfo(url).toExternalForm().toHttpUrlOrNull()
        } catch (_: Exception) {
            null
        }

    private fun tokensReadOutsidePath(
        text: String,
        url: URL?,
        tokens: Tokens,
    ): Set<String> {
        val found = LinkedHashSet<String>()
        val ok: HttpUrl? = text.toHttpUrlOrNull()
        if (ok != null) {
            for (tok in tokens.all()) {
                val inUserinfo = ok.username.contains(tok) || ok.password.contains(tok)
                val inQuery = ok.encodedQuery?.contains(tok) == true
                val inFrag = ok.fragment?.contains(tok) == true
                if (inUserinfo || inQuery || inFrag) {
                    found += tok
                }
            }
        }
        val uri = parseUriOrNull(text)
        if (uri != null) {
            for (tok in tokens.all()) {
                val inUserinfo = uri.rawUserInfo?.contains(tok) == true
                val inQuery = uri.rawQuery?.contains(tok) == true
                val inFrag = uri.rawFragment?.contains(tok) == true
                if (inUserinfo || inQuery || inFrag) {
                    found += tok
                }
            }
        }
        if (url != null) {
            val auth = url.authority
            val at = UrlParts.userinfoEndIndex(auth)
            val userinfo = if (at >= 0) auth.substring(0, at) else null
            for (tok in tokens.all()) {
                val inUserinfo = userinfo?.contains(tok) == true
                val inQuery = url.query?.contains(tok) == true
                val inFrag = url.ref?.contains(tok) == true
                if (inUserinfo || inQuery || inFrag) {
                    found += tok
                }
            }
        }
        return found
    }

    private fun parseUriOrNull(text: String): URI? =
        try {
            URI(text)
        } catch (_: Exception) {
            null
        }
}
