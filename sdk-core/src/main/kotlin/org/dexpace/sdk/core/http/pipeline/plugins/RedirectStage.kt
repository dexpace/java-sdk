/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline.plugins

import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.client.TransportFailures
import org.dexpace.sdk.core.client.selfOrAncestorAbortException
import org.dexpace.sdk.core.http.common.Headers
import org.dexpace.sdk.core.http.common.HttpHeaderName
import org.dexpace.sdk.core.http.pipeline.ChainAttributes
import org.dexpace.sdk.core.http.pipeline.Origin
import org.dexpace.sdk.core.http.pipeline.SlotStage
import org.dexpace.sdk.core.http.pipeline.descend
import org.dexpace.sdk.core.http.pipeline.events.CoreEvents
import org.dexpace.sdk.core.http.pipeline.events.EventRedactor
import org.dexpace.sdk.core.http.pipeline.events.RedirectFollowed
import org.dexpace.sdk.core.http.pipeline.events.emitIfObserved
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.exception.NetworkException
import org.dexpace.sdk.core.instrumentation.ClientLogger
import org.dexpace.sdk.core.instrumentation.LogLevel
import org.dexpace.sdk.core.instrumentation.UrlRedactor
import org.dexpace.sdk.core.internal.UrlParts
import org.dexpace.sdk.core.internal.UrlResolver
import org.dexpace.sdk.core.internal.closeQuietly
import java.io.IOException
import java.net.URL
import java.util.Locale

/**
 * Runtime [SlotStage] backing [Redirect] (SD-42, SD-46, SD-59).
 *
 * Runs iteratively across both synchronous and asynchronous drivers, allocating zero per-call
 * redirect state on calls that follow no redirects (REDIR-23, REDIR-29).
 */
internal class RedirectStage(
    private val redirect: Redirect,
    private val logger: ClientLogger?,
    private val blockCrossOriginBodyResend: Boolean = false,
) : SlotStage {
    internal fun forSidePipeline(): RedirectStage =
        if (blockCrossOriginBodyResend) {
            this
        } else {
            RedirectStage(redirect, logger, blockCrossOriginBodyResend = true)
        }

    override val description: String =
        "maxHops=${redirect.maxHops}, follow303=${redirect.follow303}, " +
            "allowSchemeDowngrade=${redirect.allowSchemeDowngrade}"

    override fun isActiveFor(
        call: Call,
        chainAttributes: ChainAttributes?,
    ): Boolean = redirect.maxHops > 0

    @Throws(IOException::class)
    override suspend fun execute(
        call: Call,
        request: Request,
        chainAttributes: ChainAttributes?,
        nextStage: Int,
    ): Response {
        val hasRetrySlot = call.requirePlan().hasRetrySlot
        var hopRequest = request
        var seenUrls: LinkedHashSet<String>? = null
        var hops = 0
        var heldResponse: Response? = null
        try {
            while (true) {
                if (!hasRetrySlot && !call.hasAttemptDeadline) {
                    call.startAttemptDeadline()
                }
                val response =
                    try {
                        call.descend(nextStage, hopRequest, chainAttributes)
                    } finally {
                        if (!hasRetrySlot && call.hasAttemptDeadline) {
                            call.stopAttemptDeadline()
                        }
                    }
                heldResponse = response
                val decision = evaluateHop(call, hopRequest, response, hops)
                if (decision == null) {
                    heldResponse = null
                    return response
                }
                var visited = seenUrls
                if (visited == null) {
                    visited = seedVisited(request)
                    seenUrls = visited
                }
                if (!visited.add(decision.targetUrl.toString())) {
                    logRedirectLoop(call, response, decision.targetUrl)
                    heldResponse = null
                    return response
                }
                checkCanContinueHop(call)
                logAndEmitHop(call, hopRequest.url, response.status.code, decision)
                heldResponse = null
                closeQuietly(response)
                hops += 1
                advanceCallForNextHop(call)
                hopRequest = decision.nextRequest
            }
        } catch (t: Throwable) {
            heldResponse?.let { closeOnError(it, t) }
            throw t
        }
    }

    @Throws(IOException::class)
    private fun checkCanContinueHop(call: Call) {
        val failure: IOException? =
            when {
                call.isSelfOrAncestorAborted() -> call.selfOrAncestorAbortException()
                call.isCallDeadlineExceededNow() -> {
                    call.cancel(byDeadline = true)
                    call.abortException()
                }
                Thread.currentThread().isInterrupted -> {
                    call.cancelByInterrupt()
                    call.abortException()
                }
                call.isAttemptDeadlineExceededNow() -> NetworkException("Attempt deadline exceeded")
                else -> null
            }
        if (failure != null) {
            throw failure
        }
    }

    private fun evaluateHop(
        call: Call,
        hopRequest: Request,
        response: Response,
        hops: Int,
    ): HopDecision? {
        val statusCode = response.status.code
        val rawLocation =
            if (hops < redirect.maxHops && isRedirectStatus(statusCode)) {
                response.headers.get(redirect.locationHeader)
            } else {
                null
            }
        if (rawLocation.isNullOrEmpty()) {
            return null
        }
        val targetUrl = resolveTarget(call, hopRequest.url, rawLocation) ?: return null
        val isCrossOrigin = !Origin.isTrusted(call, targetUrl)
        if (isBlockedSideBodyResend(isCrossOrigin, statusCode, hopRequest)) {
            return null
        }
        return if (shouldFollow(hopRequest, response, targetUrl, isCrossOrigin, call)) {
            buildHopDecision(hopRequest, statusCode, targetUrl, isCrossOrigin)
        } else {
            null
        }
    }

    private fun isBlockedSideBodyResend(
        isCrossOrigin: Boolean,
        statusCode: Int,
        hopRequest: Request,
    ): Boolean {
        val preservesBody = statusCode != SC_SEE_OTHER && hopRequest.body != null
        return blockCrossOriginBodyResend && isCrossOrigin && preservesBody
    }

    private fun resolveTarget(
        call: Call,
        baseUrl: URL,
        rawLocation: String,
    ): URL? {
        val transport = call.requirePlan().transport
        return when (val resolution = UrlResolver.resolveFollowableLink(baseUrl, rawLocation, transport)) {
            is UrlResolver.LinkResolution.Resolved -> resolution.strippedUrl
            is UrlResolver.LinkResolution.Unresolvable -> {
                logUnresolvableLocation(call, rawLocation, resolution.reason)
                null
            }
        }
    }

    private fun shouldFollow(
        hopRequest: Request,
        response: Response,
        targetUrl: URL,
        isCrossOrigin: Boolean,
        call: Call,
    ): Boolean {
        val predicate = redirect.shouldRedirect
        if (predicate != null) {
            val context =
                RedirectContext(
                    request = hopRequest,
                    response = response,
                    location = targetUrl,
                    isCrossOrigin = isCrossOrigin,
                    call = call,
                )
            return predicate.shouldRedirect(context)
        }
        val statusCode = response.status.code
        if (statusCode == SC_SEE_OTHER) {
            return redirect.follow303
        }
        return hopRequest.method in redirect.allowedMethods
    }

    private fun buildHopDecision(
        hopRequest: Request,
        statusCode: Int,
        targetUrl: URL,
        isCrossOrigin: Boolean,
    ): HopDecision {
        val isSchemeDowngrade = isHttpsToHttp(hopRequest.url, targetUrl)
        if (isSchemeDowngrade) {
            check(redirect.allowSchemeDowngrade) {
                "Redirect scheme downgrade from HTTPS to HTTP is not allowed; " +
                    "set allowSchemeDowngrade(true) to override"
            }
        }
        if (statusCode == SC_SEE_OTHER) {
            val (headers, removed) = stripHeadersFor303(hopRequest.headers)
            val nextReq =
                Request.builder()
                    .method(Method.GET)
                    .url(targetUrl)
                    .headers(headers)
                    .build()
            return HopDecision(
                targetUrl = targetUrl,
                nextRequest = nextReq,
                isCrossOrigin = isCrossOrigin,
                isSchemeDowngrade = isSchemeDowngrade,
                removedHeaders = removed,
            )
        }
        check(TransportFailures.isBodyResendable(hopRequest)) {
            "Redirect requires a replayable body when method and body are preserved; " +
                "call Request.body.toReplayable() before send."
        }
        val (headers, removed) = stripAuthorizationHeader(hopRequest.headers)
        val nextReq =
            hopRequest.newBuilder()
                .url(targetUrl)
                .headers(headers)
                .build()
        return HopDecision(
            targetUrl = targetUrl,
            nextRequest = nextReq,
            isCrossOrigin = isCrossOrigin,
            isSchemeDowngrade = isSchemeDowngrade,
            removedHeaders = removed,
        )
    }

    private fun stripAuthorizationHeader(headers: Headers): Pair<Headers, Set<String>> {
        if (!headers.contains(HttpHeaderName.AUTHORIZATION)) {
            return headers to emptySet()
        }
        val updated =
            headers.newBuilder()
                .remove(HttpHeaderName.AUTHORIZATION)
                .build()
        return updated to setOf(HttpHeaderName.AUTHORIZATION.caseSensitiveName)
    }

    private fun stripHeadersFor303(headers: Headers): Pair<Headers, Set<String>> {
        val builder = headers.newBuilder()
        var removed: LinkedHashSet<String>? = null
        if (headers.contains(HttpHeaderName.AUTHORIZATION)) {
            builder.remove(HttpHeaderName.AUTHORIZATION)
            removed = LinkedHashSet<String>().apply { add(HttpHeaderName.AUTHORIZATION.caseSensitiveName) }
        }
        for (name in headers.names()) {
            if (name.lowercase(Locale.US).startsWith(CONTENT_HEADER_PREFIX)) {
                builder.remove(name)
                val set = removed ?: LinkedHashSet<String>().also { removed = it }
                set.add(canonicalContentHeaderName(name))
            }
        }
        return builder.build() to (removed ?: emptySet())
    }

    private fun logAndEmitHop(
        call: Call,
        fromUrl: URL,
        statusCode: Int,
        decision: HopDecision,
    ) {
        val activeLogger = logger
        if (decision.isSchemeDowngrade && activeLogger != null && activeLogger.canLog(LogLevel.WARNING)) {
            activeLogger.atWarning()
                .event("http.redirect.scheme_downgrade")
                .field("from", EventRedactor.redactUrl(call, fromUrl))
                .field("to", EventRedactor.redactUrl(call, decision.targetUrl))
                .log()
        }
        if (activeLogger != null && activeLogger.canLog(LogLevel.INFO)) {
            activeLogger.atInfo()
                .event("http.redirect")
                .field("http.response.status_code", statusCode.toLong())
                .field("http.redirect.attempt", (call.hop + 1).toLong())
                .field("redirect.from_url", EventRedactor.redactUrl(call, fromUrl))
                .field("redirect.target_url", EventRedactor.redactUrl(call, decision.targetUrl))
                .log()
        }
        call.emitIfObserved(CoreEvents.REDIRECT_FOLLOWED) {
            RedirectFollowed(
                callId = call.id,
                from = EventRedactor.redactUrl(call, fromUrl),
                to = EventRedactor.redactUrl(call, decision.targetUrl),
                status = statusCode,
                isCrossOrigin = decision.isCrossOrigin,
                removedHeaders = decision.removedHeaders,
            )
        }
    }

    private fun logRedirectLoop(
        call: Call,
        response: Response,
        targetUrl: URL,
    ) {
        val activeLogger = logger
        if (activeLogger != null && activeLogger.canLog(LogLevel.WARNING)) {
            activeLogger.atWarning()
                .event("http.redirect.loop_detected")
                .field("http.response.status_code", response.status.code.toLong())
                .field("url.repeat", EventRedactor.redactUrl(call, targetUrl))
                .log()
        }
    }

    private fun logUnresolvableLocation(
        call: Call,
        rawLocation: String,
        errorType: String,
    ) {
        val activeLogger = logger
        if (activeLogger != null && activeLogger.canLog(LogLevel.WARNING)) {
            val plan = call.plan
            val allowedQuery = plan?.allowedQueryParamNames ?: UrlRedactor.DEFAULT_ALLOWED
            val secretQuery = plan?.secretQueryParamNames ?: emptySet()
            activeLogger.atWarning()
                .event("http.redirect.malformed_location")
                .field("location.raw", UrlRedactor.redactUrlValue(rawLocation, allowedQuery, secretQuery))
                .field("error.type", errorType)
                .log()
        }
    }

    private fun advanceCallForNextHop(call: Call) {
        call.hop += 1
        call.attempt = 1
        call.resetAttemptAbortHooks()
    }

    private fun seedVisited(initialRequest: Request): LinkedHashSet<String> =
        LinkedHashSet<String>().apply {
            add(initialRequest.url.toString())
        }

    private fun closeOnError(
        response: Response,
        primary: Throwable,
    ) {
        try {
            response.close()
        } catch (closeErr: Throwable) {
            if (closeErr !== primary) {
                primary.addSuppressed(closeErr)
            }
        }
    }

    private fun isHttpsToHttp(
        from: URL,
        to: URL,
    ): Boolean =
        UrlParts.asciiEqualsIgnoreCase(from.protocol, "https") &&
            UrlParts.asciiEqualsIgnoreCase(to.protocol, "http")

    private fun isRedirectStatus(code: Int): Boolean =
        code == SC_MOVED_PERMANENTLY ||
            code == SC_FOUND ||
            code == SC_SEE_OTHER ||
            code == SC_TEMPORARY_REDIRECT ||
            code == SC_PERMANENT_REDIRECT

    private fun canonicalContentHeaderName(lowerName: String): String =
        when (lowerName) {
            HttpHeaderName.CONTENT_DISPOSITION.caseInsensitiveName ->
                HttpHeaderName.CONTENT_DISPOSITION.caseSensitiveName
            HttpHeaderName.CONTENT_ENCODING.caseInsensitiveName -> HttpHeaderName.CONTENT_ENCODING.caseSensitiveName
            HttpHeaderName.CONTENT_LANGUAGE.caseInsensitiveName -> HttpHeaderName.CONTENT_LANGUAGE.caseSensitiveName
            HttpHeaderName.CONTENT_LENGTH.caseInsensitiveName -> HttpHeaderName.CONTENT_LENGTH.caseSensitiveName
            HttpHeaderName.CONTENT_LOCATION.caseInsensitiveName -> HttpHeaderName.CONTENT_LOCATION.caseSensitiveName
            HttpHeaderName.CONTENT_RANGE.caseInsensitiveName -> HttpHeaderName.CONTENT_RANGE.caseSensitiveName
            HttpHeaderName.CONTENT_TYPE.caseInsensitiveName -> HttpHeaderName.CONTENT_TYPE.caseSensitiveName
            else -> lowerName
        }

    private class HopDecision(
        val targetUrl: URL,
        val nextRequest: Request,
        val isCrossOrigin: Boolean,
        val isSchemeDowngrade: Boolean,
        val removedHeaders: Set<String>,
    )

    private companion object {
        private const val SC_MOVED_PERMANENTLY: Int = 301
        private const val SC_FOUND: Int = 302
        private const val SC_SEE_OTHER: Int = 303
        private const val SC_TEMPORARY_REDIRECT: Int = 307
        private const val SC_PERMANENT_REDIRECT: Int = 308
        private const val CONTENT_HEADER_PREFIX: String = "content-"
    }
}
