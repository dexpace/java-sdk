/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.response;

import java.io.InputStream;
import java.io.OutputStream;
import org.dexpace.sdk.core.http.common.CommonMediaTypes;
import org.dexpace.sdk.core.http.common.MediaType;
import org.dexpace.sdk.core.serde.Serde;
import org.dexpace.sdk.core.serde.TypeRef;

/**
 * Java {@link Serde} test double whose {@link #decode} returns {@code null}, simulating a thin
 * Java codec adapter that returns {@code null} for the JSON literal {@code null}.
 */
final class NullReturningSerde implements Serde {
    static final NullReturningSerde INSTANCE = new NullReturningSerde();

    private NullReturningSerde() {}

    @Override
    public MediaType getMediaType() {
        return CommonMediaTypes.APPLICATION_JSON;
    }

    @Override
    public <T> void encode(T value, TypeRef<T> type, OutputStream output) {
        throw new UnsupportedOperationException();
    }

    @Override
    public <T> T decode(InputStream input, TypeRef<T> type) {
        return null;
    }
}
