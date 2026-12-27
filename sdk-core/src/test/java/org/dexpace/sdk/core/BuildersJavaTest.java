/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.InetSocketAddress;
import java.util.Collections;
import org.dexpace.sdk.core.client.ProxyOptions;
import org.dexpace.sdk.core.config.Configuration;
import org.dexpace.sdk.core.http.common.Protocol;
import org.dexpace.sdk.core.http.request.Method;
import org.dexpace.sdk.core.http.request.Request;
import org.dexpace.sdk.core.http.response.Response;
import org.dexpace.sdk.core.http.response.Status;
import org.dexpace.sdk.core.instrumentation.ClientLogger;
import org.junit.jupiter.api.Test;

/**
 * Verifies Java callers see every renamed {@code X.Builder} nested class,
 * {@link ProxyOptions.Builder}, and the {@code Class<?>} constructor on {@link ClientLogger}.
 */
final class BuildersJavaTest {
    @Test
    void renamedBuildersAreConstructibleFromJava() {
        Request.Builder requestBuilder = new Request.Builder()
            .method(Method.GET)
            .url("https://api.example.com/v1/items");
        Request request = requestBuilder.build();
        Request.Builder copiedRequestBuilder = new Request.Builder(request);
        assertEquals(request, copiedRequestBuilder.build());

        Response.Builder responseBuilder = new Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .status(Status.OK);
        Response response = responseBuilder.build();
        Response.Builder copiedResponseBuilder = new Response.Builder(response);
        assertEquals(response.getStatus(), copiedResponseBuilder.build().getStatus());

        Configuration.Builder configBuilder = new Configuration.Builder()
            .put("DEXPACE_TIMEOUT", "5s");
        Configuration config = configBuilder.build();
        Configuration.Builder copiedConfigBuilder = new Configuration.Builder(config);
        assertEquals("5s", copiedConfigBuilder.build().get("DEXPACE_TIMEOUT"));

        ProxyOptions.Builder proxyBuilder = ProxyOptions.builder()
            .type(ProxyOptions.Type.HTTP)
            .address(InetSocketAddress.createUnresolved("proxy.example.com", 8080))
            .nonProxyHosts(Collections.singletonList("*.internal.example.com"))
            .isBypassAllHosts(false);
        ProxyOptions proxy = proxyBuilder.build();
        assertTrue(proxy.bypassesProxy("db.internal.example.com"));
        ProxyOptions modifiedProxy = proxy.newBuilder().isBypassAllHosts(true).build();
        assertTrue(modifiedProxy.getBypassAllHosts());

        ClientLogger logger = new ClientLogger(BuildersJavaTest.class);
        assertNotNull(logger);
    }
}
