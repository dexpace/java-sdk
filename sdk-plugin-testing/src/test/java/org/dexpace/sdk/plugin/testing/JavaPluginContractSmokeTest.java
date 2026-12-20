/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.plugin.testing;

import org.dexpace.sdk.core.http.common.HttpHeaderName;
import org.dexpace.sdk.core.http.pipeline.HttpPipeline;
import org.dexpace.sdk.core.http.pipeline.HttpPlugin;
import org.dexpace.sdk.core.http.pipeline.Position;
import org.dexpace.sdk.core.io.Io;
import org.dexpace.sdk.io.OkioIoProvider;
import org.junit.jupiter.api.BeforeEach;

/**
 * Verifies that a plain Java 8 test class can subclass {@link HttpPluginContract} directly without
 * Kotlin helper glue (§6.15).
 */
class JavaPluginContractSmokeTest extends HttpPluginContract {
    private static final HttpHeaderName HEADER = HttpHeaderName.fromString("X-Java-Sample");

    private final HttpPlugin sample =
            new HttpPlugin() {
                @Override
                public String getId() {
                    return "org.dexpace.sample.java";
                }

                @Override
                public void install(HttpPipeline.Builder builder) {
                    builder.onRequest(
                            Position.CALL,
                            (request, call) -> request.newBuilder().setHeader(HEADER, "ok").build());
                }
            };

    @BeforeEach
    void setUpIo() {
        Io.installProvider(OkioIoProvider.INSTANCE);
    }

    @Override
    protected HttpPlugin plugin() {
        return sample;
    }
}
