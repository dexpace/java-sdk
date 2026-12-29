/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.client

import org.dexpace.sdk.core.auth.ChallengeHandler
import org.dexpace.sdk.core.config.Configuration
import org.dexpace.sdk.core.http.common.PercentEncoding.decodeComponent
import org.dexpace.sdk.core.instrumentation.ClientLogger
import org.dexpace.sdk.core.internal.checkRequired
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI
import java.net.URISyntaxException
import java.util.Collections
import java.util.regex.Pattern
import org.dexpace.sdk.core.Builder as SdkBuilder

/**
 * Runtime carrier for HTTP proxy configuration.
 *
 * Holds the proxy [Type] and [address], an optional list of [nonProxyHosts] glob patterns,
 * inline [username] / [password] credentials, and a [challengeHandler] slot. [nonProxyHosts]
 * are compiled once at construction so per-request [bypassesProxy] lookups don't re-compile.
 *
 * Instances are immutable. Construct via [builder] (or [newBuilder] to derive a modified copy),
 * or use [fromConfiguration] to pull settings from JVM system properties and standard environment
 * variables (`HTTPS_PROXY`, `HTTP_PROXY`, `NO_PROXY`).
 *
 * ## Proxy authentication
 *
 * Proxy auth is driven by [username] / [password]. **Both shipped transports authenticate the
 * proxy with the Basic scheme only,** but they differ over HTTPS CONNECT tunnels:
 * - OkHttp transport: its `proxyAuthenticator` emits `Proxy-Authorization: Basic …` from
 *   [username] / [password], including on the HTTPS CONNECT tunnel, and answers only the
 *   proxy's own challenge, never a `407` the origin returns inside the tunnel.
 * - JDK transport: installs a `java.net.Authenticator` on the `java.net.http` client. That
 *   built-in integration answers Basic proxy challenges only; it does not implement Digest
 *   proxy auth. **Caveat:** for an HTTPS origin the `java.net.http` client refuses to send Basic
 *   proxy credentials on the `CONNECT` tunnel by default — `jdk.http.auth.tunneling.disabledSchemes`
 *   defaults to `Basic` (JDK-8168839) — so Basic proxy auth silently fails against an `https://`
 *   origin until the JVM is launched with `-Djdk.http.auth.tunneling.disabledSchemes=` (empty). The
 *   OkHttp transport has no such restriction.
 *
 * Neither transport performs Digest (or any other non-Basic scheme) proxy authentication. To
 * authenticate against a Digest-only proxy, supply your own pre-configured client — a
 * `java.net.http.HttpClient` or `OkHttpClient` carrying your own authenticator — through the
 * transport's `create(...)` entry point; the SDK uses such a client as-is and does not override
 * its proxy authentication. Each client also asks that authenticator about challenges that are
 * not the proxy's (OkHttp about a `407` the origin returns inside a tunnel, `java.net.http` about
 * an origin's `401`), so it should decline those: the KDoc of each transport's `create` shows how.
 *
 * [challengeHandler] is **currently not honoured by any shipped transport** — it is reserved for
 * a future pluggable proxy-auth mechanism. Setting it has no effect today (the transports ignore
 * it and log a warning), so supply [username] / [password] for Basic proxy authentication.
 *
 * ## Bypass-all semantics (breaking change from pre-v2 API)
 *
 * The previous API used a `listOf("*")` sentinel value in [nonProxyHosts] to signal
 * "bypass the proxy for every host". That sentinel has been replaced by the explicit
 * [bypassAllHosts] flag. Callers that previously checked `nonProxyHosts == listOf("*")`
 * must now check `bypassAllHosts == true` instead. The [nonProxyHosts] list is now a
 * real host-pattern allow-list and `"*"` in it is treated as a glob matching any host,
 * not as the bypass-all sentinel.
 */
public class ProxyOptions private constructor(
    /** Proxy protocol ([Type.HTTP], [Type.SOCKS4], or [Type.SOCKS5]). */
    public val type: Type,
    /** Socket address (`host:port`) of the proxy server. */
    public val address: InetSocketAddress,
    nonProxyHosts: List<String>,
    /** Optional Basic proxy-authentication username, or `null` when unauthenticated. */
    public val username: String?,
    /** Optional Basic proxy-authentication password, or `null` when unset. */
    public val password: String?,
    /**
     * Optional [ChallengeHandler] reserved for a future pluggable proxy-authentication mechanism,
     * or `null` when unset. Currently ignored by shipped transports (see class KDoc).
     */
    public val challengeHandler: ChallengeHandler?,
    /**
     * When `true`, the proxy is bypassed for every host regardless of [nonProxyHosts].
     * Corresponds to `NO_PROXY=*` or `http.nonProxyHosts=*` in the environment.
     *
     * **Breaking change:** the previous sentinel `listOf("*")` in [nonProxyHosts] has
     * been replaced by this flag. [fromConfiguration] sets this when the configuration
     * specifies a bare `"*"` wildcard, and returns `null` so the caller routes directly
     * without a proxy. When constructing [ProxyOptions] directly, set this flag rather
     * than placing `"*"` in [nonProxyHosts].
     */
    public val bypassAllHosts: Boolean,
) {
    /** Unmodifiable copy of the configured non-proxy host glob patterns. */
    public val nonProxyHosts: List<String> =
        if (nonProxyHosts.isEmpty()) {
            emptyList()
        } else {
            Collections.unmodifiableList(ArrayList(nonProxyHosts))
        }

    // Pre-compiled at construction so per-request matches don't re-compile.
    private val nonProxyPatterns: List<Pattern> = this.nonProxyHosts.map { compileGlob(it) }

    /**
     * Returns `true` if [host] should bypass the proxy.
     *
     * Short-circuits immediately when [bypassAllHosts] is set. Otherwise checks whether
     * [host] matches any of the configured [nonProxyHosts] glob patterns.
     */
    public fun bypassesProxy(host: String): Boolean =
        bypassAllHosts || nonProxyPatterns.any { it.matcher(host).matches() }

    /**
     * Returns a [ProxySelector] that routes through this proxy for non-bypassed hosts and returns
     * [Proxy.NO_PROXY] when [URI.getHost] is absent or [bypassesProxy] matches it.
     *
     * Maps [Type.HTTP] to [Proxy.Type.HTTP] and [Type.SOCKS4]/[Type.SOCKS5] to [Proxy.Type.SOCKS].
     */
    public fun toProxySelector(): ProxySelector {
        val javaType =
            when (type) {
                Type.HTTP -> Proxy.Type.HTTP
                Type.SOCKS4, Type.SOCKS5 -> Proxy.Type.SOCKS
            }
        val proxy = Proxy(javaType, address)
        return object : ProxySelector() {
            override fun select(uri: URI?): List<Proxy> {
                val host = uri?.host
                return listOf(if (host == null || bypassesProxy(host)) Proxy.NO_PROXY else proxy)
            }

            override fun connectFailed(
                uri: URI?,
                sa: SocketAddress?,
                ioe: IOException?,
            ) {
                // No-op: connection retries are driven by the pipeline's retry plugin.
            }
        }
    }

    /** Returns a fresh [Builder] prefilled with this configuration's fields. */
    public fun newBuilder(): Builder = Builder.from(this)

    /**
     * Renders the proxy configuration without leaking credentials. [username] and [password]
     * are masked to `***` when present so accidental log captures (and the JDK's default
     * `Object.toString()` exposure) do not surface secrets.
     *
     * If a custom [challengeHandler] holds credentials, override its `toString()` to mask
     * them — this method does not redact nested handlers.
     */
    override fun toString(): String =
        "ProxyOptions(type=$type, address=$address, nonProxyHosts=$nonProxyHosts, " +
            "username=${if (username != null) "***" else null}, " +
            "password=${if (password != null) "***" else null})"

    /**
     * Proxy protocol. [HTTP] is a CONNECT-tunneling or forward HTTP proxy; [SOCKS4] / [SOCKS5] are
     * the corresponding SOCKS variants. Transport adapters dispatch on this value to pick the right
     * `java.net.Proxy.Type`.
     */
    public enum class Type { HTTP, SOCKS4, SOCKS5 }

    /**
     * Mutable builder for [ProxyOptions]. Requires both [type] and [address] before [build].
     */
    public class Builder private constructor() : SdkBuilder<ProxyOptions> {
        private var type: Type? = null
        private var address: InetSocketAddress? = null
        private var nonProxyHosts: List<String> = emptyList()
        private var username: String? = null
        private var password: String? = null
        private var challengeHandler: ChallengeHandler? = null
        private var bypassAllHosts: Boolean = false

        private constructor(source: ProxyOptions) : this() {
            type = source.type
            address = source.address
            nonProxyHosts = source.nonProxyHosts
            username = source.username
            password = source.password
            challengeHandler = source.challengeHandler
            bypassAllHosts = source.bypassAllHosts
        }

        /** Sets the proxy protocol [Type]. Required before [build]. */
        public fun type(value: Type): Builder = apply { type = value }

        /** Sets the proxy socket [address]. Required before [build]. */
        public fun address(value: InetSocketAddress): Builder = apply { address = value }

        /** Sets the glob patterns for hosts that bypass the proxy. Copied defensively. */
        public fun nonProxyHosts(value: List<String>): Builder = apply { nonProxyHosts = value.toList() }

        /** Sets the optional Basic proxy username, or `null` to clear it. */
        public fun username(value: String?): Builder = apply { username = value }

        /** Sets the optional Basic proxy password, or `null` to clear it. */
        public fun password(value: String?): Builder = apply { password = value }

        /** Sets the optional [ChallengeHandler] slot, or `null` to clear it. */
        public fun challengeHandler(value: ChallengeHandler?): Builder = apply { challengeHandler = value }

        /** Sets whether to bypass the proxy for every host regardless of [nonProxyHosts]. */
        public fun bypassAllHosts(value: Boolean): Builder = apply { bypassAllHosts = value }

        /**
         * Materializes the immutable [ProxyOptions].
         *
         * @throws IllegalStateException if [type] or [address] has not been set.
         * @throws IllegalArgumentException if [type] is [Type.HTTP] and [username] contains `:`, which
         *   RFC 7617 section 2 makes invalid in the Basic credential the transports send an HTTP proxy
         *   (AUTH-14). A SOCKS username may hold one (RFC 1929 section 2).
         */
        override fun build(): ProxyOptions {
            require(type != Type.HTTP || username?.contains(':') != true) {
                "username must not contain ':' (RFC 7617 section 2)"
            }
            return ProxyOptions(
                type = checkRequired("type", type),
                address = checkRequired("address", address),
                nonProxyHosts = nonProxyHosts,
                username = username,
                password = password,
                challengeHandler = challengeHandler,
                bypassAllHosts = bypassAllHosts,
            )
        }

        internal companion object {
            @JvmSynthetic
            internal fun create(): Builder = Builder()

            @JvmSynthetic
            internal fun from(source: ProxyOptions): Builder = Builder(source)
        }
    }

    public companion object {
        /**
         * Logger seam. `internal var` (not `private val`) so tests can inject a fake SLF4J-backed
         * [ClientLogger] to assert what the invalid-configuration warnings hold. Not part of the public API.
         */
        @get:JvmSynthetic
        @set:JvmSynthetic
        internal var logger: ClientLogger = ClientLogger(ProxyOptions::class.java)

        /** Returns a fresh [Builder] for [ProxyOptions]. */
        @JvmStatic
        public fun builder(): Builder = Builder.create()

        // Splitters per source: env var `NO_PROXY` uses comma; system property `http.nonProxyHosts`
        // uses pipe. Each respects a preceding backslash as an escape so `"a\,b,c"` -> ["a,b", "c"].
        private val ENV_SPLIT: Pattern = Pattern.compile("(?<!\\\\),")
        private val PROP_SPLIT: Pattern = Pattern.compile("(?<!\\\\)\\|")

        // Upper bound for TCP port numbers (IANA: 0-65535, 16-bit unsigned). Used to validate
        // proxy port configuration before constructing an InetSocketAddress.
        private const val MAX_PORT = 65535

        // Extra slack for the StringBuilder used by `compileGlob` so common glob expansions
        // (`*` → `.*`, `.` → `\\.`) don't reallocate. Tuned, not load-bearing.
        private const val GLOB_BUILDER_SLACK = 8

        /**
         * Reads proxy settings from [config] (which exposes system properties + env vars).
         * Returns null when no proxy is configured or when configuration is invalid. System
         * properties take precedence over env vars (JDK convention).
         *
         * Recognised keys:
         * - System property `https.proxyHost` / `https.proxyPort` / `https.proxyUser` /
         *   `https.proxyPassword` (preferred).
         * - System property `http.proxyHost` / `http.proxyPort` (fallback).
         * - System property `http.nonProxyHosts` (pipe-separated, backslash-escapable).
         * - Env var `HTTPS_PROXY` / `HTTP_PROXY` — full URL form
         *   `http://user:pass@proxy:8080`.
         * - Env var `NO_PROXY` — comma-separated, supports `*` wildcard or `"*"` to bypass
         *   the proxy for everything (returns null).
         *
         * Layered config resolution legitimately fans out into several short-circuit
         * returns (bypass-all, sysprop layer hit, env-var fallback). Refactoring to a
         * single return would obscure the precedence rules.
         */
        @Suppress("ReturnCount")
        @JvmStatic
        public fun fromConfiguration(config: Configuration): ProxyOptions? {
            // 1. System property layer first: prefer https.* then fall back to http.*.
            // Use getProperty (case-preserving) — not get(...) — because these keys live as
            // system properties only and the JVM convention is camelCase (`https.proxyHost`).
            val httpsHost = config.getProperty("https.proxyHost")
            val httpHost = config.getProperty("http.proxyHost")
            val sysHost = httpsHost ?: httpHost
            val sysPortRaw =
                when {
                    httpsHost != null -> config.getProperty("https.proxyPort")
                    httpHost != null -> config.getProperty("http.proxyPort")
                    else -> null
                }
            val sysUser = config.getProperty("https.proxyUser")
            val sysPassword = config.getProperty("https.proxyPassword")

            // Resolve non-proxy host list with system property winning over env var.
            val (nonProxyHosts, bypassAll) = resolveNonProxyHosts(config)
            // NO_PROXY = "*" (or sysprop equivalent) → bypass everything; no proxy applies.
            if (bypassAll) return null

            if (!sysHost.isNullOrEmpty()) {
                val port = parsePort(sysPortRaw) ?: return null
                return buildOptions(sysHost, port, sysUser, sysPassword, nonProxyHosts)
            }

            // 2. Env var layer: HTTPS_PROXY then HTTP_PROXY.
            val envProxyUrl = config.get(Configuration.HTTPS_PROXY) ?: config.get(Configuration.HTTP_PROXY)
            if (envProxyUrl.isNullOrEmpty()) return null

            return parseProxyUrl(envProxyUrl, nonProxyHosts)
        }

        /**
         * Resolves proxy settings from the process environment and JVM system properties (a
         * [Configuration] with no overrides), returning the configured [ProxyOptions] or `null`
         * when the environment configures no proxy (or bypasses it entirely via `NO_PROXY=*`). A
         * convenience over [fromConfiguration], so callers — chiefly the shipped transports'
         * `proxyFromEnvironment()` builder hooks — don't repeat the lookup. Call
         * [fromConfiguration] directly to supply explicit overrides or hermetic test seams.
         *
         * Strictly opt-in from a transport's perspective: nothing consults the environment until
         * this (or [fromConfiguration]) is called.
         */
        @JvmStatic
        public fun fromEnvironment(): ProxyOptions? = fromConfiguration(Configuration.builder().build())

        /**
         * Parses a full proxy URL (`http://user:pass@proxy:8080`) into a [ProxyOptions].
         * Returns null on any parse/validation failure (proxies are optional — never throw).
         *
         * The warnings here and in [buildOptions] hold no part of [url], nor the [URISyntaxException] that
         * quotes it, as any part may be a credential (XCUT-19): `http://user:12345678`, a value without its
         * host, parses as the host `user` and a port. Nor do they pass it through `UrlRedactor`, which masks
         * userinfo only where it finds an authority and so keeps the password of a value such as `user:pass`.
         */
        private fun parseProxyUrl(
            url: String,
            nonProxyHosts: List<String>,
        ): ProxyOptions? {
            val uri =
                try {
                    URI(url)
                } catch (e: URISyntaxException) {
                    logger.atWarning()
                        .event("proxy.config.invalid")
                        .field("reason", e.reason)
                        .log("Could not parse proxy URL; ignoring")
                    return null
                }

            val host = uri.host
            if (host.isNullOrEmpty()) {
                logger.atWarning()
                    .event("proxy.config.invalid")
                    .log("Proxy URL has no valid host; ignoring")
                return null
            }

            val rawPort = uri.port
            // URI.getPort returns -1 when absent. The user *must* specify a port — we don't
            // guess defaults (80/443) because the request's target scheme is unrelated to the
            // proxy's listen port.
            if (rawPort !in 0..MAX_PORT) {
                logger.atWarning()
                    .event("proxy.config.invalid")
                    .log("Proxy URL port missing or out of range; ignoring")
                return null
            }

            val (user, pass) = extractUserInfo(uri.rawUserInfo)
            return buildOptions(host, rawPort, user, pass, nonProxyHosts)
        }

        /**
         * Splits a raw (still percent-encoded) URI `userinfo` component (`user`, `user:pass`, or
         * absent) into a decoded username / password pair. The split is on the first literal
         * colon, before decoding, so an encoded colon (`%3A`) stays inside its half: in the
         * password it is kept, and in the username [Builder.build] refuses it (AUTH-14) rather
         * than it moving the split.
         */
        private fun extractUserInfo(rawUserInfo: String?): Pair<String?, String?> {
            if (rawUserInfo.isNullOrEmpty()) {
                return null to null
            }
            val colon = rawUserInfo.indexOf(':')
            return if (colon >= 0) {
                decodeComponent(rawUserInfo.substring(0, colon)) to decodeComponent(rawUserInfo.substring(colon + 1))
            } else {
                decodeComponent(rawUserInfo) to null
            }
        }

        /**
         * Constructs a [ProxyOptions] for the given [host] / [port] / credential triple.
         * Returns null and logs at warning when the settings are unusable: [InetSocketAddress]
         * rejects [host] or [port], or [Builder.build] refuses [user] (AUTH-14). The warning holds
         * neither [host] nor [port], which [parseProxyUrl] may have read from a password.
         */
        private fun buildOptions(
            host: String,
            port: Int,
            user: String?,
            pass: String?,
            nonProxyHosts: List<String>,
        ): ProxyOptions? =
            try {
                builder()
                    .type(Type.HTTP)
                    .address(InetSocketAddress(host, port))
                    .nonProxyHosts(nonProxyHosts)
                    .username(user)
                    .password(pass)
                    .build()
            } catch (t: IllegalArgumentException) {
                logger.atWarning()
                    .event("proxy.config.invalid")
                    .cause(t)
                    .log("Invalid proxy settings; ignoring")
                null
            }

        /**
         * Resolves the effective non-proxy host list.
         *
         * System property `http.nonProxyHosts` (pipe-separated) wins over env var
         * `NO_PROXY` (comma-separated). Returns a pair of (hostList, bypassAll) where
         * `bypassAll` is `true` when the configured value is the single bare `*` wildcard
         * — the caller returns `null` in that case so the consumer routes directly.
         */
        private fun resolveNonProxyHosts(config: Configuration): Pair<List<String>, Boolean> {
            fun classify(parts: List<String>): Pair<List<String>, Boolean> =
                if (parts.size == 1 && parts[0] == "*") emptyList<String>() to true else parts to false

            val sysProp = config.getProperty("http.nonProxyHosts")
            if (!sysProp.isNullOrEmpty()) {
                return classify(splitAndUnescape(sysProp, PROP_SPLIT, '|'))
            }
            val envVar = config.get(Configuration.NO_PROXY)
            if (!envVar.isNullOrEmpty()) {
                return classify(splitAndUnescape(envVar, ENV_SPLIT, ','))
            }
            return emptyList<String>() to false
        }

        /**
         * Split [raw] by [splitter] and strip the backslash escape character preceding the
         * literal [separator] so `"a\,b,c"` -> `["a,b", "c"]`. Empty fragments are dropped.
         */
        private fun splitAndUnescape(
            raw: String,
            splitter: Pattern,
            separator: Char,
        ): List<String> {
            val escaped = "\\$separator"
            val literal = separator.toString()
            return splitter.split(raw)
                .filter { it.isNotEmpty() }
                .map { it.replace(escaped, literal).trim() }
        }

        /** Strict port parser. Returns null when [raw] is missing, non-numeric, or out of range. */
        private fun parsePort(raw: String?): Int? {
            if (raw == null) return null
            val n = raw.toIntOrNull()
            if (n == null) {
                logger.atWarning()
                    .event("proxy.config.invalid")
                    .field("port", raw)
                    .log("Proxy port is not numeric; ignoring")
                return null
            }
            if (n !in 0..MAX_PORT) {
                logger.atWarning()
                    .event("proxy.config.invalid")
                    .field("port", n)
                    .log("Proxy port out of range; ignoring")
                return null
            }
            return n
        }

        /** Converts a shell-style glob (`*.internal.example.com`, `127.*`) to a regex `Pattern`. */
        @JvmSynthetic
        internal fun compileGlob(pattern: String): Pattern {
            val regex =
                buildString(pattern.length + GLOB_BUILDER_SLACK) {
                    for (c in pattern) {
                        when (c) {
                            '*' -> append(".*")
                            '?' -> append('.')
                            '.', '\\', '+', '(', ')', '[', ']', '{', '}', '^', '$', '|' -> append('\\').append(c)
                            else -> append(c)
                        }
                    }
                }
            // `Pattern.matches()` semantics require full-string match; CASE_INSENSITIVE so
            // `*.example.com` matches `API.EXAMPLE.COM` (host names are case-insensitive).
            return Pattern.compile(regex, Pattern.CASE_INSENSITIVE)
        }

        // Note: the previous BYPASS_ALL sentinel (listOf("*")) has been replaced by the
        // explicit bypassAllHosts: Boolean field on ProxyOptions. See the class-level KDoc.
    }
}
