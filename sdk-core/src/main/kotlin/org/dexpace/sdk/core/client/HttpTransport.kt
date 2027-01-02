/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.client

import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.internal.UrlSyntax
import java.io.IOException
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.net.URL
import java.util.concurrent.CompletionStage

/**
 * Low-level HTTP transport Service Provider Interface (SPI) invoked by `HttpPipeline`.
 *
 * Implementations execute a single HTTP exchange on the wire without following redirects,
 * performing retries, or answering origin authentication challenges. A delegating transport MUST
 * pass [Call] unchanged to its delegate (never substituting [Call.NONE]) and delegate [canSend]
 * and [isNonBlocking] so nested trust roots, abort cascades, and execution-mode classification
 * remain intact. To nest another pipeline as a transport, use
 * [org.dexpace.sdk.core.http.pipeline.HttpPipeline.asTransport], which hands on whom the call
 * trusts; a custom transport that calls `send` instead starts a new call rooted at a redirect's
 * target origin and can authenticate there.
 *
 * ## Timeouts and cancellation
 * Transports call [TransportFailures.checkBeforeSend] before sending, bound time-to-headers by
 * `call.remainingTime()`, register an abort action via `call.onAbort` where the native client supports
 * cancellation, and classify native failures through [TransportFailures.classify] and
 * [TransportFailures.classifyInterrupted].
 *
 * ## Non-blocking execution
 * Override [executeAsync] ONLY when the transport starts the exchange without blocking the
 * calling thread; the default returns `null`, signaling the pipeline engine to run [execute] on
 * the call's executor instead. The engine calls [executeAsync] only where awaiting its stage frees
 * the thread: a blocking call, and what an interceptor proceeds to, run [execute] on the thread
 * they hold, so a non-blocking transport implements both. An [executeAsync] calls
 * [TransportFailures.checkBeforeSendAsync] before sending and completes its stage with failures
 * classified by [TransportFailures.classifyAsync], which, unlike their blocking twins, ignore the
 * submitting thread's interrupt flag.
 */
public fun interface HttpTransport : AutoCloseable {
    /**
     * Executes a single HTTP exchange for [request] under [call], blocking until response headers
     * arrive or the exchange fails.
     *
     * @throws IOException on transport, timeout, cancellation, or deadline failure.
     */
    @Throws(IOException::class)
    public fun execute(
        request: Request,
        call: Call,
    ): Response

    /**
     * Executes [request] outside a pipeline using [Call.NONE].
     *
     * @throws IOException on transport, timeout, or interrupt failure.
     */
    @Throws(IOException::class)
    public fun execute(request: Request): Response = execute(request, Call.NONE)

    /**
     * Starts a non-blocking HTTP exchange for [request] under [call] and returns a
     * [CompletionStage] that completes with the [Response] once headers arrive, or `null` when
     * this transport does not offer a non-blocking path. A blocking call, and what an interceptor
     * proceeds to, use [execute] instead.
     */
    public fun executeAsync(
        request: Request,
        call: Call,
    ): CompletionStage<Response>? = null

    /**
     * Returns `true` when this transport offers a non-blocking [executeAsync] path, or `false`
     * when it falls back to blocking [execute].
     *
     * By default, inspects whether this concrete class overrides [executeAsync], or inherits an
     * override of it (the default on [HttpTransport] returns `null`). A delegating transport that
     * forwards both [execute] and [executeAsync] to a wrapped transport should override this method
     * to delegate as well (`override fun isNonBlocking(): Boolean = delegate.isNonBlocking()`) so
     * pipeline description, fast-path selection, and nested `asTransport()` classify it accurately.
     * Override it too where a supertype has an unrelated method that could take a [Request] and a [Call] and
     * return a [CompletionStage], as a generic one such as `BiFunction.apply` can: it may be taken for an
     * [executeAsync].
     */
    public fun isNonBlocking(): Boolean =
        try {
            val found = javaClass.getMethod("executeAsync", Request::class.java, Call::class.java)
            if (found.declaringClass == HttpTransport::class.java) {
                inheritsOverrideOf(found, javaClass)
            } else {
                isExecuteAsyncOverride(found)
            }
        } catch (_: NoSuchMethodException) {
            false
        }

    /**
     * Returns `true` when this transport would attempt to send a request to [url] rather than
     * refusing it before dispatch (for example, rejecting unsupported schemes, malformed hosts, or
     * out-of-range ports). Defaults to `true`, except for URLs with a malformed authority or path
     * boundary — an `http` or `https` URL with no authority (RFC 9110 section 4.2.1), a non-empty
     * authority paired with a non-empty path not starting with `'/'` (RFC 3986 §3.3
     * `path-abempty`), or an authority containing `'?'`, `'#'`, `'/'`, or `'\\'` — which every
     * transport refuses (TRANSPORT-38).
     */
    public fun canSend(url: URL): Boolean = !UrlSyntax.hasMalformedAuthorityOrPath(url)

    /** Releases transport-owned resources. Default implementation is a no-op. */
    override fun close() {
        // Default no-op.
    }
}

/**
 * Whether [type] inherits an override of [default], [HttpTransport]'s `executeAsync`, that [Class.getMethod]
 * passed over. On JDK 8 it does so where a superclass implements [HttpTransport] and an interface [type]
 * also implements overrides the method. A type that cannot be read counts as having none.
 */
private fun inheritsOverrideOf(
    default: Method,
    type: Class<*>,
): Boolean =
    type.anyMethod(ifUnreadable = false) {
        it.name == default.name &&
            it.parameterTypes.contentEquals(default.parameterTypes) &&
            isExecuteAsyncOverride(it)
    }

/**
 * Whether [method], an `executeAsync`, is or may call one other than [HttpTransport]'s default.
 *
 * A bridge a compiler added is no override: it only calls a method its class would otherwise inherit. Kotlin
 * adds one, in every `-jvm-default` mode but `no-compatibility`, to each class that implements an interface
 * with default methods, [HttpTransport]'s own included. javac adds one to a public class that inherits the
 * method from a package-private one, and to a class that inherits it from a superclass that is no transport
 * and declares it with a narrower return type or with type parameters.
 *
 * Reflection does not say which method a bridge calls. It counts as an override unless every method above it
 * can be read and none but [HttpTransport]'s default could be the one. So an unrelated method there whose types
 * allow it counts, and so does a supertype naming a class missing at run time.
 */
private fun isExecuteAsyncOverride(method: Method): Boolean {
    val owner = method.declaringClass
    if (!method.isBridge) {
        return owner != HttpTransport::class.java
    }
    return (listOfNotNull(owner.superclass) + owner.interfaces).any { supertype ->
        supertype.anyMethod(ifUnreadable = true) { it.fitsExecuteAsync() && isExecuteAsyncOverride(it) }
    }
}

/** Whether any public method matches [predicate], or [ifUnreadable] where one names a class missing at run time. */
private fun Class<*>.anyMethod(
    ifUnreadable: Boolean,
    predicate: (Method) -> Boolean,
): Boolean =
    try {
        methods.any(predicate)
    } catch (_: LinkageError) {
        ifUnreadable
    } catch (_: RuntimeException) {
        // A class loader may throw its own exception for a class it cannot find.
        ifUnreadable
    }

/**
 * Whether an `executeAsync` bridge could call this method. The name is not asked for, as a shrinker renames an
 * inherited method that [HttpTransport] does not declare. Type parameters can widen each type, and one for the
 * result may erase to any bound of it, so only a final type that is no [CompletionStage] rules a method out.
 * An abstract method counts, as an interface compiled with `-jvm-default=disable` declares its defaults so.
 */
private fun Method.fitsExecuteAsync(): Boolean =
    !Modifier.isStatic(modifiers) &&
        parameterCount == 2 &&
        parameterTypes[0].isAssignableFrom(Request::class.java) &&
        parameterTypes[1].isAssignableFrom(Call::class.java) &&
        (CompletionStage::class.java.isAssignableFrom(returnType) || !Modifier.isFinal(returnType.modifiers))
