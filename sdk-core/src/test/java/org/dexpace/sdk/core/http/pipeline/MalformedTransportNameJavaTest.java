/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline;

import org.dexpace.sdk.core.client.Call;
import org.dexpace.sdk.core.client.HttpTransport;
import org.dexpace.sdk.core.http.request.Request;
import org.dexpace.sdk.core.http.response.Response;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Constructor;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A pipeline names a transport whose class name JDK 8's {@code Class.getSimpleName()} rejects with
 * {@code InternalError: Malformed class name}: that of a nested class not joined to its enclosing
 * class's name by a {@code $}, as Scala compiles one nested in two objects. {@code javac} always
 * writes the {@code $}, so the test loads {@link MalformedNameHost} with it replaced. Later JDKs read the name
 * from the class file and never throw.
 */
class MalformedTransportNameJavaTest {
    /** Defines {@link MalformedNameHost} and its nested class itself, the latter with the {@code $} an X. */
    private static final class RenamingLoader extends ClassLoader {
        private static final String HOST = MalformedNameHost.class.getName();

        RenamingLoader() {
            super(MalformedTransportNameJavaTest.class.getClassLoader());
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (!name.startsWith(HOST)) {
                return super.loadClass(name, resolve);
            }
            Class<?> loaded = findLoadedClass(name);
            return loaded != null ? loaded : define(name);
        }

        private Class<?> define(String name) throws ClassNotFoundException {
            String original = name.replace("HostXTransport", "Host$Transport");
            try (InputStream in = getParent().getResourceAsStream(original.replace('.', '/') + ".class")) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                for (int b = in.read(); b >= 0; b = in.read()) {
                    out.write(b);
                }
                // One byte per char and names of equal length, so the constant pool stays valid.
                byte[] renamed =
                    out.toString("ISO-8859-1")
                        .replace("Host$Transport", "HostXTransport")
                        .getBytes(StandardCharsets.ISO_8859_1);
                return defineClass(name, renamed, 0, renamed.length);
            } catch (IOException e) {
                throw new ClassNotFoundException(name, e);
            }
        }
    }

    @Test
    void describeAndToStringNameTheTransport() throws Exception {
        Class<?> transportClass = new RenamingLoader().loadClass(MalformedNameHost.class.getName() + "XTransport");
        Constructor<?> constructor = transportClass.getDeclaredConstructor();
        constructor.setAccessible(true);
        HttpTransport transport = (HttpTransport) constructor.newInstance();
        if ("1.8".equals(System.getProperty("java.specification.version"))) {
            assertThrows(InternalError.class, transportClass::getSimpleName);
        }

        HttpPipeline.Builder builder = HttpPipeline.builder(transport);
        HttpPipeline pipeline = builder.build();

        assertTrue(pipeline.describe().contains("Transport (blocking)"), pipeline.describe());
        assertTrue(pipeline.toString().endsWith("Transport)"), pipeline.toString());
        assertTrue(builder.toString().endsWith("Transport)"), builder.toString());
    }
}

/** Top-level, as the renamed copy lives in another loader and may not reach a package-private outer class. */
class MalformedNameHost {
    static final class Transport implements HttpTransport {
        @Override
        public Response execute(Request request, Call call) {
            throw new UnsupportedOperationException("not called");
        }
    }
}
