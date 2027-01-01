/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.auth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.Collections;
import java.util.List;
import org.dexpace.sdk.core.client.Call;
import org.dexpace.sdk.core.http.common.HttpHeaderName;
import org.dexpace.sdk.core.http.common.Protocol;
import org.dexpace.sdk.core.http.pipeline.HttpPipeline;
import org.dexpace.sdk.core.http.pipeline.plugins.Auth;
import org.dexpace.sdk.core.http.request.Request;
import org.dexpace.sdk.core.http.request.RequestOptions;
import org.dexpace.sdk.core.http.response.Response;
import org.dexpace.sdk.core.http.response.Status;
import org.dexpace.sdk.core.testing.FakeHttpTransport;
import org.junit.jupiter.api.Test;

/**
 * Verifies Java 8 ergonomics for {@link Authenticator}, {@link ApiKeyAuthenticator},
 * {@link HttpBasicAuthenticator}, {@link TokenRequest}, {@link TokenCredential},
 * {@link HttpBearerAuthenticator}, and {@link Auth} (AUTH-39, AUTH-42, AUTH-45, PLUG-13, PLUG-14).
 */
final class AuthJavaInteropTest {
    private static final class MinimalJavaAuthenticator implements Authenticator {
        @Override
        public String getScheme() {
            return "javaMin";
        }

        @Override
        public Request authenticate(Request request, Call call, List<String> scopes)
                throws IOException {
            return request.newBuilder().setHeader("Authorization", "JavaMin token").build();
        }
    }

    @Test
    void minimalJavaAuthenticatorUsesInterfaceDefaults() throws Exception {
        MinimalJavaAuthenticator auth = new MinimalJavaAuthenticator();
        assertEquals(
                Collections.singleton(HttpHeaderName.AUTHORIZATION), auth.getSecretHeaders());
        assertTrue(auth.getSecretQueryParameters().isEmpty());

        Request req = Request.builder().get().url("https://api.example/java").build();
        assertNull(auth.authenticateAsync(req, Call.NONE, Collections.emptyList()));

        Response dummy401 =
                Response.builder()
                        .request(req)
                        .status(Status.UNAUTHORIZED)
                        .protocol(Protocol.HTTP_1_1)
                        .build();
        assertNull(auth.onChallenge(req, dummy401, Call.NONE, Collections.emptyList()));

        FakeHttpTransport transport =
                new FakeHttpTransport()
                        .respond(
                                (r, c) ->
                                        Response.builder()
                                                .request(r)
                                                .status(Status.OK)
                                                .protocol(Protocol.HTTP_1_1)
                                                .build());
        HttpPipeline pipeline =
                HttpPipeline.builder(transport)
                        .install(
                                Auth.builder()
                                        .addAuthenticator(auth)
                                        .addAuthenticator(
                                                ApiKeyAuthenticator.header(
                                                        "apiKey",
                                                        HttpHeaderName.of("X-Api-Key"),
                                                        "j-key"))
                                        .addAuthenticator(
                                                new HttpBasicAuthenticator("basic", "u", "p"))
                                        .defaultSecurity(SecurityRequirement.of("javaMin"))
                                        .build())
                        .build();

        try (Response resp = pipeline.send(req)) {
            assertEquals(200, resp.getStatus().getCode());
        }
        assertEquals(
                "JavaMin token",
                transport.getRequests().get(0).getHeaders().get(HttpHeaderName.AUTHORIZATION));

        RequestOptions keyOpts =
                RequestOptions.builder().security(SecurityRequirement.of("apiKey")).build();
        try (Response resp = pipeline.send(req, keyOpts)) {
            assertEquals(200, resp.getStatus().getCode());
        }
        assertEquals("j-key", transport.getRequests().get(1).getHeaders().get("X-Api-Key"));
    }

    @Test
    void tokenCredentialLambdaAndBearerAuthenticatorWorkFromJava() throws Exception {
        TokenRequest tokenRequest = TokenRequest.of(Collections.singletonList("items:read"));
        assertEquals(Collections.singletonList("items:read"), tokenRequest.getScopes());

        TokenCredential lambdaCredential =
                (req, sender) -> new BearerToken("java-tok-" + req.getScopes().get(0), null);

        HttpBearerAuthenticator bearer = new HttpBearerAuthenticator("oauth", lambdaCredential);
        FakeHttpTransport transport =
                new FakeHttpTransport()
                        .respond(
                                (r, c) ->
                                        Response.builder()
                                                .request(r)
                                                .status(Status.OK)
                                                .protocol(Protocol.HTTP_1_1)
                                                .build());
        HttpPipeline pipeline =
                HttpPipeline.builder(transport)
                        .install(
                                Auth.builder()
                                        .addAuthenticator(bearer)
                                        .defaultSecurity(
                                                SecurityRequirement.of("oauth", "items:read"))
                                        .build())
                        .build();
        assertNull(lambdaCredential.getTokenAsync(tokenRequest, pipeline));

        Request request = Request.builder().get().url("https://api.example/items").build();
        try (Response resp = pipeline.send(request)) {
            assertEquals(200, resp.getStatus().getCode());
        }
        assertEquals(
                "Bearer java-tok-items:read",
                transport.getRequests().get(0).getHeaders().get(HttpHeaderName.AUTHORIZATION));
    }

    @Test
    void nullReturningJavaTokenCredentialThrowsIllegalStateException() {
        TokenCredential nullCredential = (req, sender) -> null;
        HttpBearerAuthenticator bearer = new HttpBearerAuthenticator("oauth", nullCredential);
        FakeHttpTransport transport =
                new FakeHttpTransport()
                        .respond(
                                (r, c) ->
                                        Response.builder()
                                                .request(r)
                                                .status(Status.OK)
                                                .protocol(Protocol.HTTP_1_1)
                                                .build());
        HttpPipeline pipeline =
                HttpPipeline.builder(transport)
                        .install(
                                Auth.builder()
                                        .addAuthenticator(bearer)
                                        .defaultSecurity(SecurityRequirement.of("oauth"))
                                        .build())
                        .build();

        Request request = Request.builder().get().url("https://api.example/items").build();
        IllegalStateException thrown =
                org.junit.jupiter.api.Assertions.assertThrows(
                        IllegalStateException.class, () -> pipeline.send(request));
        assertTrue(thrown.getMessage().contains("null"));
    }

    @Test
    void digestAuthenticatorWorksFromJava() {
        HttpDigestAuthenticator digest = new HttpDigestAuthenticator("digest", "alice", "secret");
        FakeHttpTransport transport =
                new FakeHttpTransport()
                        .respond(
                                (r, c) -> {
                                    if (r.getHeaders().get(HttpHeaderName.AUTHORIZATION) == null) {
                                        return Response.builder()
                                                .request(r)
                                                .status(Status.UNAUTHORIZED)
                                                .protocol(Protocol.HTTP_1_1)
                                                .addHeader(
                                                        "WWW-Authenticate",
                                                        "Digest realm=\"api\", nonce=\"n1\", qop=\"auth\", algorithm=SHA-256")
                                                .build();
                                    }
                                    return Response.builder()
                                            .request(r)
                                            .status(Status.OK)
                                            .protocol(Protocol.HTTP_1_1)
                                            .build();
                                });
        HttpPipeline pipeline =
                HttpPipeline.builder(transport)
                        .install(
                                Auth.builder()
                                        .addAuthenticator(digest)
                                        .defaultSecurity(SecurityRequirement.of("digest"))
                                        .build())
                        .build();

        Request request = Request.builder().get().url("https://api.example/items").build();
        try (Response resp = pipeline.send(request)) {
            assertEquals(200, resp.getStatus().getCode());
        }
        String authHeader =
                transport.getRequests().get(1).getHeaders().get(HttpHeaderName.AUTHORIZATION);
        assertTrue(authHeader != null && authHeader.startsWith("Digest "));
    }

    @Test
    void clientCredentialsGrantWorksFromJava() {
        org.dexpace.sdk.core.serde.Serde stubSerde =
                new org.dexpace.sdk.core.serde.Serde() {
                    @Override
                    public org.dexpace.sdk.core.http.common.MediaType getMediaType() {
                        return org.dexpace.sdk.core.http.common.CommonMediaTypes.APPLICATION_JSON;
                    }

                    @Override
                    public <T> void encode(
                            T value,
                            org.dexpace.sdk.core.serde.TypeRef<T> type,
                            java.io.OutputStream output) {}

                    @Override
                    @SuppressWarnings("unchecked")
                    public <T> T decode(
                            java.io.InputStream input, org.dexpace.sdk.core.serde.TypeRef<T> type) {
                        java.util.Map<String, Object> map = new java.util.LinkedHashMap<>();
                        map.put("access_token", "java-cc-token");
                        map.put("token_type", "Bearer");
                        map.put("expires_in", 3600);
                        return (T) map;
                    }
                };
        ClientCredentialsGrant grant =
                ClientCredentialsGrant.builder()
                        .tokenUrl("https://api.example/oauth/token")
                        .clientId("java-client")
                        .clientSecret("java-secret")
                        .serde(stubSerde)
                        .clientAuthentication(ClientAuthentication.BASIC)
                        .parameter("audience", "https://api.example")
                        .defaultLifetime(java.time.Duration.ofMinutes(30))
                        .build();
        HttpBearerAuthenticator bearer = new HttpBearerAuthenticator("oauth", grant);
        FakeHttpTransport transport =
                new FakeHttpTransport()
                        .respond(
                                (r, c) ->
                                        Response.builder()
                                                .request(r)
                                                .status(Status.OK)
                                                .protocol(Protocol.HTTP_1_1)
                                                .body(
                                                        org.dexpace.sdk.core.http.response.ResponseBody.create(
                                                                org.dexpace.sdk.core.io.Io.getProvider()
                                                                        .source("{}".getBytes(java.nio.charset.StandardCharsets.UTF_8)),
                                                                org.dexpace.sdk.core.http.common.CommonMediaTypes
                                                                        .APPLICATION_JSON))
                                                .build());
        HttpPipeline pipeline =
                HttpPipeline.builder(transport)
                        .install(
                                Auth.builder()
                                        .addAuthenticator(bearer)
                                        .defaultSecurity(SecurityRequirement.of("oauth", "read"))
                                        .build())
                        .build();

        Request request = Request.builder().get().url("https://api.example/v1/items").build();
        try (Response resp = pipeline.send(request)) {
            assertEquals(200, resp.getStatus().getCode());
        }
        assertEquals(
                "Bearer java-cc-token",
                transport.getRequests().get(1).getHeaders().get(HttpHeaderName.AUTHORIZATION));
    }
}
