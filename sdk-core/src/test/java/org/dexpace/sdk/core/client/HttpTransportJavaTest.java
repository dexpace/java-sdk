/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.client;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Future;
import org.dexpace.sdk.core.http.request.Request;
import org.dexpace.sdk.core.http.response.Response;
import org.junit.jupiter.api.Test;

/** Verifies how {@link HttpTransport#isNonBlocking()} classifies transports javac compiled (TRANSPORT-34). */
final class HttpTransportJavaTest {
    static class HiddenBlocking implements HttpTransport {
        @Override
        public Response execute(Request request, Call call) {
            throw new IllegalStateException("not sent");
        }
    }

    static class HiddenAsync extends HiddenBlocking {
        @Override
        public CompletionStage<Response> executeAsync(Request request, Call call) {
            return new CompletableFuture<>();
        }
    }

    public static final class ExposedBlocking extends HiddenBlocking {}

    public static final class ExposedAsync extends HiddenAsync {}

    interface AsyncTransport extends HttpTransport {
        @Override
        default CompletionStage<Response> executeAsync(Request request, Call call) {
            return new CompletableFuture<>();
        }
    }

    static class AsyncBesideBlockingSuperclass extends HiddenBlocking implements AsyncTransport {}

    static class AsyncBesideBlockingSuperclassSubclass extends AsyncBesideBlockingSuperclass {}

    /** Overloads executeAsync, and has a method of another name with its types. */
    static class BlockingBesideOtherMethods extends HiddenBlocking {
        public CompletionStage<Response> executeAsync(Object request, Object call) {
            return new CompletableFuture<>();
        }

        public CompletionStage<Response> start(Request request, Call call) {
            return new CompletableFuture<>();
        }
    }

    /** Has an executeAsync, but is no transport itself. */
    static class HiddenAsyncSupport {
        public CompletionStage<Response> executeAsync(Request request, Call call) {
            return new CompletableFuture<>();
        }
    }

    public static class NarrowAsyncSupport {
        public CompletableFuture<Response> executeAsync(Request request, Call call) {
            return new CompletableFuture<>();
        }
    }

    /** Its executeAsync erases to other parameter types than HttpTransport declares. */
    public static class GenericAsyncSupport<Q, C> {
        public CompletionStage<Response> executeAsync(Q request, C call) {
            return new CompletableFuture<>();
        }
    }

    public static class GenericResultSupport<S> {
        public S executeAsync(Request request, Call call) {
            return null;
        }
    }

    public static final class AsyncFromGenericResult
            extends GenericResultSupport<CompletionStage<Response>> implements HttpTransport {
        @Override
        public Response execute(Request request, Call call) {
            throw new IllegalStateException("not sent");
        }
    }

    /** Its result erases to Future, which is unrelated to CompletionStage. */
    public static class BoundedResultSupport<
            S extends Future<Response> & CompletionStage<Response>> {
        public S executeAsync(Request request, Call call) {
            return null;
        }
    }

    public static final class AsyncFromBoundedResult
            extends BoundedResultSupport<CompletableFuture<Response>> implements HttpTransport {
        @Override
        public Response execute(Request request, Call call) {
            throw new IllegalStateException("not sent");
        }
    }

    /** A final result type that is a CompletionStage. */
    public static final class Stage extends CompletableFuture<Response> {}

    public static class FinalResultSupport {
        public Stage executeAsync(Request request, Call call) {
            return new Stage();
        }
    }

    public static final class AsyncFromFinalResult extends FinalResultSupport
            implements HttpTransport {
        @Override
        public Response execute(Request request, Call call) {
            throw new IllegalStateException("not sent");
        }
    }

    /** Static, so no transport's executeAsync. */
    public static class StaticExecuteAsync {
        public static CompletionStage<Response> executeAsync(Request request, Call call) {
            return new CompletableFuture<>();
        }
    }

    public static final class AsyncFromGenericSupport extends GenericAsyncSupport<Request, Call>
            implements HttpTransport {
        @Override
        public Response execute(Request request, Call call) {
            throw new IllegalStateException("not sent");
        }
    }

    public static final class AsyncFromHiddenSupport extends HiddenAsyncSupport
            implements HttpTransport {
        @Override
        public Response execute(Request request, Call call) {
            throw new IllegalStateException("not sent");
        }
    }

    public static final class AsyncFromNarrowSupport extends NarrowAsyncSupport
            implements HttpTransport {
        @Override
        public Response execute(Request request, Call call) {
            throw new IllegalStateException("not sent");
        }
    }

    @Test
    void executeOnlyTransportIsBlocking() {
        assertFalse(new HiddenBlocking().isNonBlocking());
        assertFalse(new ExposedBlocking().isNonBlocking());
        assertFalse(new BlockingBesideOtherMethods().isNonBlocking());
    }

    /** JDK 8's Class.getMethod finds HttpTransport's default here, through the superclass. */
    @Test
    void overrideFromAnInterfaceBesideABlockingSuperclassIsNonBlocking() {
        assertTrue(new AsyncBesideBlockingSuperclass().isNonBlocking());
        assertTrue(new AsyncBesideBlockingSuperclassSubclass().isNonBlocking());
    }

    /** javac gives a public class a bridge to each public method of a superclass that is not public. */
    @Test
    void overrideReachedThroughAVisibilityBridgeIsNonBlocking() throws Exception {
        assertTrue(
                ExposedAsync.class
                        .getMethod("executeAsync", Request.class, Call.class)
                        .isBridge());
        assertTrue(new HiddenAsync().isNonBlocking());
        assertTrue(new ExposedAsync().isNonBlocking());
    }

    /**
     * The superclass that declares executeAsync need not be a transport. javac also adds a bridge where that
     * superclass declares it with a narrower return type or with type parameters.
     */
    @Test
    void overrideFromASuperclassThatIsNoTransportIsNonBlocking() {
        assertTrue(new AsyncFromHiddenSupport().isNonBlocking());
        assertTrue(new AsyncFromNarrowSupport().isNonBlocking());
        assertTrue(new AsyncFromGenericSupport().isNonBlocking());
        assertTrue(new AsyncFromGenericResult().isNonBlocking());
        assertTrue(new AsyncFromBoundedResult().isNonBlocking());
        assertTrue(new AsyncFromFinalResult().isNonBlocking());
    }
}

// Top-level, as a class loader of its own cannot load a nested class apart from the one around it.

class BlockingBase implements HttpTransport {
    @Override
    public Response execute(Request request, Call call) {
        throw new IllegalStateException("not sent");
    }
}

interface BindableInterface {
    /** Never called: only its signature matters. */
    default void bindTo(MissingDependency dependency) {}
}

final class BlockingBindable extends BlockingBase implements BindableInterface {}
