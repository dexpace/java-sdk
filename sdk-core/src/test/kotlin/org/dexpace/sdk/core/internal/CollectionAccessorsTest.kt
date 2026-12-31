/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.internal

import org.dexpace.sdk.core.auth.ApiKeyAuthenticator
import org.dexpace.sdk.core.auth.AuthChallenge
import org.dexpace.sdk.core.auth.AuthChallengeParser
import org.dexpace.sdk.core.auth.Authenticator
import org.dexpace.sdk.core.auth.SecurityRequirement
import org.dexpace.sdk.core.auth.TokenRequest
import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.client.ProxyOptions
import org.dexpace.sdk.core.http.common.ETag
import org.dexpace.sdk.core.http.common.Headers
import org.dexpace.sdk.core.http.common.HttpHeaderName
import org.dexpace.sdk.core.http.common.MediaType
import org.dexpace.sdk.core.http.common.Protocol
import org.dexpace.sdk.core.http.common.QueryParams
import org.dexpace.sdk.core.http.common.RequestConditions
import org.dexpace.sdk.core.http.pipeline.HttpPipeline
import org.dexpace.sdk.core.http.pipeline.HttpPlugin
import org.dexpace.sdk.core.http.pipeline.events.RedirectFollowed
import org.dexpace.sdk.core.http.pipeline.events.SecretStripped
import org.dexpace.sdk.core.http.pipeline.plugins.Idempotency
import org.dexpace.sdk.core.http.pipeline.plugins.Logging
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.MultipartBody
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestBody
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.Status
import org.dexpace.sdk.core.http.sse.ServerSentEvent
import org.dexpace.sdk.core.instrumentation.ClientLogger
import org.dexpace.sdk.core.instrumentation.UrlRedactor
import org.dexpace.sdk.core.operation.OperationRequest
import org.dexpace.sdk.core.pagination.CursorResult
import org.dexpace.sdk.core.pagination.Page
import org.dexpace.sdk.core.pagination.PageResult
import org.dexpace.sdk.core.serde.JsonValue
import java.io.File
import java.net.InetSocketAddress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Verifies HTTP-5 (CD-6, #253, #304, #506): every public collection accessor and static collection
 * field in `sdk-core/api/sdk-core.api` returns an unmodifiable collection (including nested
 * collections and map entries) and resists caller-side mutation after construction.
 *
 * The test parses `sdk-core/api/sdk-core.api` directly and fails whenever a new collection-returning
 * method or static collection field is added without a row in [TABLE] (or when a row becomes stale).
 */
class CollectionAccessorsTest {
    private val sampleRequest: Request = Request.get("https://api.example.com/items")
    private val sampleResponse: Response =
        Response.builder()
            .request(sampleRequest)
            .protocol(Protocol.HTTP_1_1)
            .status(Status.OK)
            .build()

    /**
     * Table of every public static field and method in `sdk-core/api/sdk-core.api` whose type or
     * return type is `java.util.List`, `Set`, `Map`, or `Collection`.
     *
     * Keys follow the canonical API-dump form:
     * - static field: `<internal-class>#<field-name>`
     * - method: `<internal-class>.<method-name>(<jvm-param-descriptors>)`
     */
    private val table: Map<String, () -> Unit> =
        linkedMapOf(
            // ---- Static fields (5) ----
            "org/dexpace/sdk/core/http/pipeline/plugins/Idempotency#DEFAULT_METHODS" to {
                assertUnmodifiableSet(Idempotency.DEFAULT_METHODS, Method.DELETE)
            },
            "org/dexpace/sdk/core/http/pipeline/plugins/Logging#DEFAULT_ALLOWED_HEADERS" to {
                assertUnmodifiableSet(Logging.DEFAULT_ALLOWED_HEADERS, HttpHeaderName.AUTHORIZATION)
            },
            "org/dexpace/sdk/core/http/response/Status#CANONICAL" to {
                assertUnmodifiableList(Status.CANONICAL, Status.fromCode(599))
            },
            "org/dexpace/sdk/core/instrumentation/ClientLogger#DEFAULT_MDC_KEYS" to {
                assertUnmodifiableSet(ClientLogger.DEFAULT_MDC_KEYS, "injected.key")
            },
            "org/dexpace/sdk/core/instrumentation/UrlRedactor#DEFAULT_ALLOWED" to {
                assertUnmodifiableSet(UrlRedactor.DEFAULT_ALLOWED, "token")
            },
            // ---- Auth ----
            "org/dexpace/sdk/core/auth/ApiKeyAuthenticator.getSecretHeaders()" to {
                val headerAuth = ApiKeyAuthenticator.header("apiKey", HttpHeaderName.of("X-Api-Key"), "secret")
                val queryAuth = ApiKeyAuthenticator.query("apiKey", "api_key", "secret")
                assertUnmodifiableSet(headerAuth.secretHeaders, HttpHeaderName.AUTHORIZATION)
                assertUnmodifiableSet(queryAuth.secretHeaders, HttpHeaderName.AUTHORIZATION)
            },
            "org/dexpace/sdk/core/auth/ApiKeyAuthenticator.getSecretQueryParameters()" to {
                val queryAuth = ApiKeyAuthenticator.query("apiKey", "api_key", "secret")
                val headerAuth = ApiKeyAuthenticator.header("apiKey", HttpHeaderName.of("X-Api-Key"), "secret")
                assertUnmodifiableSet(queryAuth.secretQueryParameters, "injected")
                assertUnmodifiableSet(headerAuth.secretQueryParameters, "injected")
            },
            "org/dexpace/sdk/core/auth/Authenticator.getSecretHeaders()" to {
                val minimal =
                    object : Authenticator {
                        override val scheme: String = "custom"

                        override fun authenticate(
                            request: Request,
                            call: Call,
                            scopes: List<String>,
                        ): Request = request
                    }
                assertUnmodifiableSet(minimal.secretHeaders, HttpHeaderName.COOKIE)
            },
            "org/dexpace/sdk/core/auth/Authenticator.getSecretQueryParameters()" to {
                val minimal =
                    object : Authenticator {
                        override val scheme: String = "custom"

                        override fun authenticate(
                            request: Request,
                            call: Call,
                            scopes: List<String>,
                        ): Request = request
                    }
                assertUnmodifiableSet(minimal.secretQueryParameters, "token")
            },
            "org/dexpace/sdk/core/auth/AuthChallenge.getParameters()" to {
                val source = linkedMapOf("realm" to "api", "nonce" to "abc")
                val multi = AuthChallenge("digest", source)
                source["injected"] = "x"
                assertEquals(mapOf("realm" to "api", "nonce" to "abc"), multi.parameters)
                assertUnmodifiableMap(multi.parameters, "evil", "1")
                assertUnmodifiableMap(AuthChallenge("basic", mapOf("realm" to "api")).parameters, "evil", "1")
                assertUnmodifiableMap(AuthChallenge("bearer", emptyMap()).parameters, "evil", "1")
            },
            "org/dexpace/sdk/core/auth/AuthChallengeParser.parse(Ljava/lang/String;)" to {
                val multi = AuthChallengeParser.parse("Basic realm=\"a\", Bearer realm=\"b\"")
                assertEquals(2, multi.size)
                assertUnmodifiableList(multi, AuthChallenge("evil", emptyMap()))
                val single = AuthChallengeParser.parse("Bearer realm=\"b\"")
                assertEquals(1, single.size)
                assertUnmodifiableList(single, AuthChallenge("evil", emptyMap()))
                assertUnmodifiableList(AuthChallengeParser.parse(""), AuthChallenge("evil", emptyMap()))
            },
            "org/dexpace/sdk/core/auth/SecurityRequirement.getAlternatives()" to {
                val scopes = mutableListOf("read", "write")
                val altMap = linkedMapOf("oauth" to scopes, "apiKey" to listOf("scope1"))
                val req =
                    SecurityRequirement.builder()
                        .addAlternative(altMap)
                        .addAlternative(mapOf("basic" to emptyList()))
                        .build()
                scopes.add("admin")
                altMap["injected"] = listOf("x")
                assertEquals(listOf("read", "write"), req.alternatives[0]["oauth"])
                assertUnmodifiableList(req.alternatives, emptyMap())
                for (alt in req.alternatives) {
                    assertUnmodifiableMap(alt, "evil", emptyList())
                    for (scopeList in alt.values) {
                        assertUnmodifiableList(scopeList, "admin")
                    }
                }
                val single = SecurityRequirement.of("oauth", "read")
                assertUnmodifiableList(single.alternatives, emptyMap())
                assertUnmodifiableMap(single.alternatives[0], "evil", emptyList())
                assertUnmodifiableList(single.alternatives[0]["oauth"]!!, "admin")
            },
            "org/dexpace/sdk/core/auth/TokenRequest.getScopes()" to {
                val src = mutableListOf("read", "write")
                val multi = TokenRequest.of(src)
                src.add("admin")
                assertEquals(listOf("read", "write"), multi.scopes)
                assertUnmodifiableList(multi.scopes, "admin")
                assertUnmodifiableList(TokenRequest.of(listOf("read")).scopes, "admin")
                assertUnmodifiableList(TokenRequest.of(emptyList()).scopes, "admin")
            },
            // ---- Client ----
            "org/dexpace/sdk/core/client/ProxyOptions.getNonProxyHosts()" to {
                val src = mutableListOf("localhost", "*.internal")
                val multi =
                    ProxyOptions.builder()
                        .type(ProxyOptions.Type.HTTP)
                        .address(InetSocketAddress.createUnresolved("proxy.example", 8080))
                        .nonProxyHosts(src)
                        .build()
                src.add("evil.example")
                assertEquals(listOf("localhost", "*.internal"), multi.nonProxyHosts)
                assertUnmodifiableList(multi.nonProxyHosts, "evil.example")
                val single =
                    ProxyOptions.builder()
                        .type(ProxyOptions.Type.HTTP)
                        .address(InetSocketAddress.createUnresolved("proxy.example", 8080))
                        .nonProxyHosts(listOf("localhost"))
                        .build()
                assertUnmodifiableList(single.nonProxyHosts, "evil.example")
                val empty =
                    ProxyOptions.builder()
                        .type(ProxyOptions.Type.HTTP)
                        .address(InetSocketAddress.createUnresolved("proxy.example", 8080))
                        .build()
                assertUnmodifiableList(empty.nonProxyHosts, "evil.example")
            },
            // ---- HTTP common ----
            "org/dexpace/sdk/core/http/common/Headers.entries()" to {
                val multi =
                    Headers.builder()
                        .add("Accept", "application/json")
                        .add("Accept", "text/plain")
                        .add("X-One", "1")
                        .build()
                assertUnmodifiableEntrySet(multi.entries(), "x-evil", listOf("v")) { values ->
                    assertUnmodifiableList(values, "injected")
                }
                val single = Headers.builder().add("Accept", "application/json").build()
                assertUnmodifiableEntrySet(single.entries(), "x-evil", listOf("v")) { values ->
                    assertUnmodifiableList(values, "injected")
                }
                assertUnmodifiableSet(Headers.EMPTY.entries(), dummyEntry("x-evil", listOf("v")))
            },
            "org/dexpace/sdk/core/http/common/Headers.names()" to {
                val multi = Headers.builder().add("Accept", "*/*").add("X-One", "1").build()
                assertUnmodifiableSet(multi.names(), "x-evil")
                val single = Headers.builder().add("Accept", "*/*").build()
                assertUnmodifiableSet(single.names(), "x-evil")
                assertUnmodifiableSet(Headers.EMPTY.names(), "x-evil")
            },
            "org/dexpace/sdk/core/http/common/Headers.values(Ljava/lang/String;)" to {
                val headers =
                    Headers.builder()
                        .add("Accept", "application/json")
                        .add("Accept", "text/plain")
                        .add("X-One", "1")
                        .build()
                assertUnmodifiableList(headers.values("Accept"), "injected")
                assertUnmodifiableList(headers.values("X-One"), "injected")
                assertUnmodifiableList(headers.values("X-Missing"), "injected")
            },
            "org/dexpace/sdk/core/http/common/Headers.values(Lorg/dexpace/sdk/core/http/common/HttpHeaderName;)" to {
                val headers =
                    Headers.builder()
                        .add(HttpHeaderName.ACCEPT, "application/json")
                        .add(HttpHeaderName.ACCEPT, "text/plain")
                        .add(HttpHeaderName.USER_AGENT, "sdk")
                        .build()
                assertUnmodifiableList(headers.values(HttpHeaderName.ACCEPT), "injected")
                assertUnmodifiableList(headers.values(HttpHeaderName.USER_AGENT), "injected")
                assertUnmodifiableList(headers.values(HttpHeaderName.ETAG), "injected")
            },
            "org/dexpace/sdk/core/http/common/MediaType.component3()" to {
                val mt = MediaType.of("text", "plain", mapOf("charset" to "utf-8", "q" to "0.9"))
                assertUnmodifiableMap(mt.component3(), "evil", "1")
                assertUnmodifiableMap(MediaType.APPLICATION_JSON.component3(), "evil", "1")
            },
            "org/dexpace/sdk/core/http/common/MediaType.getParameters()" to {
                val src = linkedMapOf("charset" to "utf-8", "q" to "0.9")
                val multi = MediaType.of("text", "plain", src)
                src["evil"] = "1"
                assertEquals(mapOf("charset" to "utf-8", "q" to "0.9"), multi.parameters)
                assertUnmodifiableMap(multi.parameters, "evil", "1")
                val single = MediaType.parse("text/plain; charset=utf-8")
                assertUnmodifiableMap(single.parameters, "evil", "1")
                assertUnmodifiableMap(MediaType.APPLICATION_JSON.parameters, "evil", "1")
            },
            "org/dexpace/sdk/core/http/common/QueryParams.entries()" to {
                val multi = QueryParams.builder().add("a", "1").add("a", "2").add("b", "3").build()
                assertUnmodifiableEntrySet(multi.entries(), "evil", listOf("1")) { values ->
                    assertUnmodifiableList(values, "injected")
                }
                val single = QueryParams.builder().add("a", "1").build()
                assertUnmodifiableEntrySet(single.entries(), "evil", listOf("1")) { values ->
                    assertUnmodifiableList(values, "injected")
                }
                assertUnmodifiableSet(QueryParams.EMPTY.entries(), dummyEntry("evil", listOf("1")))
            },
            "org/dexpace/sdk/core/http/common/QueryParams.names()" to {
                val multi = QueryParams.builder().add("a", "1").add("b", "2").build()
                assertUnmodifiableSet(multi.names(), "evil")
                val single = QueryParams.builder().add("a", "1").build()
                assertUnmodifiableSet(single.names(), "evil")
                assertUnmodifiableSet(QueryParams.EMPTY.names(), "evil")
            },
            "org/dexpace/sdk/core/http/common/QueryParams.values(Ljava/lang/String;)" to {
                val params = QueryParams.builder().add("a", "1").add("a", "2").add("b", "3").build()
                assertUnmodifiableList(params.values("a"), "injected")
                assertUnmodifiableList(params.values("b"), "injected")
                assertUnmodifiableList(params.values("missing"), "injected")
            },
            "org/dexpace/sdk/core/http/common/RequestConditions.getIfMatch()" to {
                val multi = RequestConditions.builder().ifMatch(ETag.strong("a")).ifMatch(ETag.strong("b")).build()
                assertUnmodifiableList(multi.ifMatch, ETag.strong("c"))
                val single = RequestConditions.builder().ifMatch(ETag.strong("a")).build()
                assertUnmodifiableList(single.ifMatch, ETag.strong("c"))
                val empty = RequestConditions.builder().build()
                assertUnmodifiableList(empty.ifMatch, ETag.strong("c"))
            },
            "org/dexpace/sdk/core/http/common/RequestConditions.getIfNoneMatch()" to {
                val multi =
                    RequestConditions.builder()
                        .ifNoneMatch(ETag.strong("a"))
                        .ifNoneMatch(ETag.strong("b"))
                        .build()
                assertUnmodifiableList(multi.ifNoneMatch, ETag.strong("c"))
                val single = RequestConditions.builder().ifNoneMatch(ETag.strong("a")).build()
                assertUnmodifiableList(single.ifNoneMatch, ETag.strong("c"))
                val empty = RequestConditions.builder().build()
                assertUnmodifiableList(empty.ifNoneMatch, ETag.strong("c"))
            },
            // ---- Pipeline & events ----
            "org/dexpace/sdk/core/http/pipeline/HttpPlugin.getRequiredPlugins()" to {
                val plugin =
                    object : HttpPlugin {
                        override val id: String = "test.plugin"

                        override fun install(builder: HttpPipeline.Builder) = Unit
                    }
                assertUnmodifiableSet(plugin.requiredPlugins, "other.plugin")
            },
            "org/dexpace/sdk/core/http/pipeline/events/RedirectFollowed.getRemovedHeaderNames()" to {
                val multi = RedirectFollowed(1L, "https://a", "https://b", 302, true, setOf("authorization", "cookie"))
                assertUnmodifiableSet(multi.removedHeaderNames, "x-evil")
                val single = RedirectFollowed(1L, "https://a", "https://b", 302, true, setOf("authorization"))
                assertUnmodifiableSet(single.removedHeaderNames, "x-evil")
                val empty = RedirectFollowed(1L, "https://a", "https://b", 302, false, emptySet())
                assertUnmodifiableSet(empty.removedHeaderNames, "x-evil")
            },
            "org/dexpace/sdk/core/http/pipeline/events/SecretStripped.getHeaderNames()" to {
                val multi = SecretStripped(1L, setOf("authorization", "cookie"), emptySet(), "https://b")
                assertUnmodifiableSet(multi.headerNames, "x-evil")
                val single = SecretStripped(1L, setOf("authorization"), emptySet(), "https://b")
                assertUnmodifiableSet(single.headerNames, "x-evil")
                val empty = SecretStripped(1L, emptySet(), emptySet(), "https://b")
                assertUnmodifiableSet(empty.headerNames, "x-evil")
            },
            "org/dexpace/sdk/core/http/pipeline/events/SecretStripped.getQueryParameterNames()" to {
                val multi = SecretStripped(1L, emptySet(), setOf("api_key", "token"), "https://b")
                assertUnmodifiableSet(multi.queryParameterNames, "evil")
                val single = SecretStripped(1L, emptySet(), setOf("api_key"), "https://b")
                assertUnmodifiableSet(single.queryParameterNames, "evil")
                val empty = SecretStripped(1L, emptySet(), emptySet(), "https://b")
                assertUnmodifiableSet(empty.queryParameterNames, "evil")
            },
            // ---- Request & SSE ----
            "org/dexpace/sdk/core/http/request/MultipartBody.getParts()" to {
                val p1 = MultipartBody.Part.create("a", RequestBody.create("1"))
                val p2 = MultipartBody.Part.create("b", RequestBody.create("2"))
                val multi = MultipartBody.builder().addPart(p1).addPart(p2).build()
                assertUnmodifiableList(multi.parts, p1)
                val single = MultipartBody.builder().addPart(p1).build()
                assertUnmodifiableList(single.parts, p1)
            },
            "org/dexpace/sdk/core/http/sse/ServerSentEvent.component3()" to {
                val multi = ServerSentEvent(data = listOf("a", "b"))
                assertUnmodifiableList(multi.component3(), "c")
                assertUnmodifiableList(ServerSentEvent(data = listOf("a")).component3(), "c")
                assertUnmodifiableList(ServerSentEvent().component3(), "c")
            },
            "org/dexpace/sdk/core/http/sse/ServerSentEvent.getData()" to {
                val src = mutableListOf("a", "b")
                val multi = ServerSentEvent(data = src)
                src.add("c")
                assertEquals(listOf("a", "b"), multi.data)
                assertUnmodifiableList(multi.data, "c")
                assertUnmodifiableList(ServerSentEvent(data = listOf("a")).data, "c")
                assertUnmodifiableList(ServerSentEvent().data, "c")
            },
            // ---- Operation & Pagination ----
            "org/dexpace/sdk/core/operation/OperationRequest.pathParams()" to {
                val op =
                    object : OperationRequest {
                        override val method: Method = Method.GET
                        override val pathTemplate: String = "/items"
                    }
                assertUnmodifiableMap(op.pathParams(), "id", "1")
            },
            "org/dexpace/sdk/core/pagination/CursorResult.getItems()" to {
                val src = mutableListOf("a", "b")
                val multi = CursorResult(src, "next")
                src.add("c")
                assertEquals(listOf("a", "b"), multi.items)
                assertUnmodifiableList(multi.items, "c")
                assertUnmodifiableList(CursorResult(listOf("a"), null).items, "c")
                assertUnmodifiableList(CursorResult(emptyList<String>(), null).items, "c")
            },
            "org/dexpace/sdk/core/pagination/Page.getItems()" to {
                val src = mutableListOf("a", "b")
                val multi = Page(sampleResponse, src)
                src.add("c")
                assertEquals(listOf("a", "b"), multi.items)
                assertUnmodifiableList(multi.items, "c")
                assertUnmodifiableList(Page(sampleResponse, listOf("a")).items, "c")
                assertUnmodifiableList(Page(sampleResponse, emptyList<String>()).items, "c")
            },
            "org/dexpace/sdk/core/pagination/PageResult.getItems()" to {
                val src = mutableListOf("a", "b")
                val multi = PageResult(src, null)
                src.add("c")
                assertEquals(listOf("a", "b"), multi.items)
                assertUnmodifiableList(multi.items, "c")
                assertUnmodifiableList(PageResult(listOf("a"), null).items, "c")
                assertUnmodifiableList(PageResult(emptyList<String>(), null).items, "c")
            },
            // ---- Serde ----
            "org/dexpace/sdk/core/serde/JsonValue\$JsonArray.getElements()" to {
                val src = mutableListOf<JsonValue>(JsonValue.JsonString("a"), JsonValue.JsonString("b"))
                val multi = JsonValue.JsonArray.of(src)
                src.add(JsonValue.JsonString("c"))
                assertEquals(2, multi.elements.size)
                assertUnmodifiableList(multi.elements, JsonValue.JsonNull)
                assertUnmodifiableList(JsonValue.JsonArray.of(listOf(JsonValue.JsonNull)).elements, JsonValue.JsonNull)
                assertUnmodifiableList(JsonValue.JsonArray.EMPTY.elements, JsonValue.JsonNull)
            },
            "org/dexpace/sdk/core/serde/JsonValue\$JsonObject.getMembers()" to {
                val src =
                    linkedMapOf<String, JsonValue>(
                        "a" to JsonValue.JsonString("1"),
                        "b" to JsonValue.JsonString("2"),
                    )
                val multi = JsonValue.JsonObject.of(src)
                src["c"] = JsonValue.JsonNull
                assertEquals(2, multi.members.size)
                assertUnmodifiableMap(multi.members, "c", JsonValue.JsonNull)
                assertUnmodifiableMap(
                    JsonValue.JsonObject.of(mapOf("a" to JsonValue.JsonNull)).members,
                    "c",
                    JsonValue.JsonNull,
                )
                assertUnmodifiableMap(JsonValue.JsonObject.EMPTY.members, "c", JsonValue.JsonNull)
            },
        )

    @Test
    fun `table matches every collection field and method in sdk-core api dump`() {
        val discovered = parseCollectionMembers(locateSdkCoreApi())
        val expectedKeys = discovered - EXCLUDED_ABSTRACT_SPI
        val missing = expectedKeys - table.keys
        assertTrue(
            missing.isEmpty(),
            "Collection-returning API member(s) missing from CollectionAccessorsTest.table: $missing",
        )
        val stale = table.keys - expectedKeys
        assertTrue(
            stale.isEmpty(),
            "Stale row(s) in CollectionAccessorsTest.table not present in sdk-core.api: $stale",
        )
        val staleExclusions = EXCLUDED_ABSTRACT_SPI - discovered
        assertTrue(
            staleExclusions.isEmpty(),
            "Stale exclusion(s) in EXCLUDED_ABSTRACT_SPI not present in sdk-core.api: $staleExclusions",
        )
    }

    @Test
    fun `every public collection accessor and constant refuses mutation`() {
        for ((key, check) in table) {
            try {
                check()
            } catch (e: AssertionError) {
                throw AssertionError("Collection immutability check failed for $key: ${e.message}", e)
            }
        }
    }

    private fun <T> assertUnmodifiableList(
        list: List<T>,
        sample: T,
    ) {
        assertFailsWith<UnsupportedOperationException>("add should fail on $list") {
            CollectionMutationProbe.add(list, sample)
        }
        if (list.isNotEmpty()) {
            assertFailsWith<UnsupportedOperationException>("set(0, ...) should fail on $list") {
                CollectionMutationProbe.set(list, 0, sample)
            }
            assertFailsWith<UnsupportedOperationException>("removeAt(0) should fail on $list") {
                CollectionMutationProbe.removeAt(list, 0)
            }
            assertFailsWith<UnsupportedOperationException>("clear should fail on non-empty $list") {
                CollectionMutationProbe.clear(list)
            }
            assertFailsWith<UnsupportedOperationException>("iterator.remove should fail on $list") {
                CollectionMutationProbe.removeFirstViaIterator(list)
            }
        }
    }

    private fun <T> assertUnmodifiableSet(
        set: Set<T>,
        sample: T,
    ) {
        assertFailsWith<UnsupportedOperationException>("add should fail on $set") {
            CollectionMutationProbe.add(set, sample)
        }
        if (set.isNotEmpty()) {
            val existing = set.first()
            assertFailsWith<UnsupportedOperationException>("remove should fail on $set") {
                CollectionMutationProbe.remove(set, existing)
            }
            assertFailsWith<UnsupportedOperationException>("clear should fail on non-empty $set") {
                CollectionMutationProbe.clear(set)
            }
            assertFailsWith<UnsupportedOperationException>("iterator.remove should fail on $set") {
                CollectionMutationProbe.removeFirstViaIterator(set)
            }
        }
    }

    private fun <K, V> assertUnmodifiableMap(
        map: Map<K, V>,
        sampleKey: K,
        sampleValue: V,
    ) {
        assertFailsWith<UnsupportedOperationException>("put should fail on $map") {
            CollectionMutationProbe.put(map, sampleKey, sampleValue)
        }
        if (map.isNotEmpty()) {
            val firstKey = map.keys.first()
            assertFailsWith<UnsupportedOperationException>("remove should fail on $map") {
                CollectionMutationProbe.removeKey(map, firstKey)
            }
            assertFailsWith<UnsupportedOperationException>("clear should fail on non-empty $map") {
                CollectionMutationProbe.clearMap(map)
            }
            assertFailsWith<UnsupportedOperationException>("keySet.clear should fail on $map") {
                CollectionMutationProbe.clearKeys(map)
            }
            assertFailsWith<UnsupportedOperationException>("values.clear should fail on $map") {
                CollectionMutationProbe.clearValues(map)
            }
            assertFailsWith<UnsupportedOperationException>("entry.setValue should fail on $map") {
                CollectionMutationProbe.setEntryValue(map.entries.first(), sampleValue)
            }
        }
    }

    private fun <K, V> assertUnmodifiableEntrySet(
        entries: Set<Map.Entry<K, V>>,
        sampleKey: K,
        sampleValue: V,
        checkValue: (V) -> Unit,
    ) {
        assertUnmodifiableSet(entries, dummyEntry(sampleKey, sampleValue))
        for (entry in entries) {
            assertFailsWith<UnsupportedOperationException>("entry.setValue should fail on $entry") {
                CollectionMutationProbe.setEntryValue(entry, sampleValue)
            }
            checkValue(entry.value)
        }
    }

    private fun <K, V> dummyEntry(
        key: K,
        value: V,
    ): Map.Entry<K, V> = java.util.AbstractMap.SimpleImmutableEntry(key, value)

    private fun locateSdkCoreApi(): File {
        val candidates =
            listOf(
                File("api/sdk-core.api"),
                File("sdk-core/api/sdk-core.api"),
            )
        return candidates.firstOrNull { it.isFile }
            ?: error("Could not locate sdk-core/api/sdk-core.api from working dir ${File(".").absolutePath}")
    }

    private fun parseCollectionMembers(apiFile: File): Set<String> {
        val classHeader = Regex("""^public\b.*\b(?:class|interface)\s+(\S+)""")
        val staticField =
            Regex(
                """^\tpublic\s+static\s+final\s+field\s+(\S+)\s+Ljava/util/(?:List|Set|Map|Collection);$""",
            )
        val methodDecl =
            Regex(
                """^\tpublic\b.*\bfun\s+(\S+)\s+(\([^)]*\))Ljava/util/(?:List|Set|Map|Collection);$""",
            )

        val members = LinkedHashSet<String>()
        var currentClass: String? = null
        for (line in apiFile.readLines()) {
            val classMatch = classHeader.find(line)
            if (classMatch != null) {
                currentClass = classMatch.groupValues[1]
            } else {
                val owner = currentClass
                if (owner != null) {
                    val fieldMatch = staticField.find(line)
                    if (fieldMatch != null) {
                        members.add("$owner#${fieldMatch.groupValues[1]}")
                    } else {
                        val methodMatch = methodDecl.find(line)
                        if (methodMatch != null) {
                            members.add("$owner.${methodMatch.groupValues[1]}${methodMatch.groupValues[2]}")
                        }
                    }
                }
            }
        }
        return members
    }

    private companion object {
        /**
         * Abstract SPI methods with no SDK implementation in `sdk-core`. Tracked explicitly so any
         * removal or rename is caught by the stale-exclusion check.
         */
        val EXCLUDED_ABSTRACT_SPI: Set<String> =
            setOf(
                "org/dexpace/sdk/core/pagination/ItemsExtractor.extract(Lorg/dexpace/sdk/core/http/response/Response;)",
            )
    }
}
