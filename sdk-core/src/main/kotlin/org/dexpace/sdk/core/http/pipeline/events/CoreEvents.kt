/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline.events

/**
 * Well-known [EventDefinition] constants raised by the pipeline runtime and built-in plugins
 * (SD-70, EVT-4).
 */
public object CoreEvents {
    /** Raised by the runtime before `CALL` handlers execute. */
    @JvmField
    public val CALL_STARTED: EventDefinition<CallStarted> =
        EventDefinition.of("dexpace.call.started", CallStarted::class.java)

    /** Raised by the runtime as the final event of a call after its terminal outcome is known. */
    @JvmField
    public val CALL_FINISHED: EventDefinition<CallFinished> =
        EventDefinition.of("dexpace.call.finished", CallFinished::class.java)

    /** Raised by the runtime immediately before each transport attempt send. */
    @JvmField
    public val ATTEMPT_STARTED: EventDefinition<AttemptStarted> =
        EventDefinition.of("dexpace.attempt.started", AttemptStarted::class.java)

    /** Raised by the runtime after each transport attempt receives headers or fails. */
    @JvmField
    public val ATTEMPT_FINISHED: EventDefinition<AttemptFinished> =
        EventDefinition.of("dexpace.attempt.finished", AttemptFinished::class.java)

    /** Raised by the Retry plugin before waiting to schedule the next attempt. */
    @JvmField
    public val RETRY_SCHEDULED: EventDefinition<RetryScheduled> =
        EventDefinition.of("dexpace.retry.scheduled", RetryScheduled::class.java)

    /** Raised by the Redirect plugin when following a redirect hop. */
    @JvmField
    public val REDIRECT_FOLLOWED: EventDefinition<RedirectFollowed> =
        EventDefinition.of("dexpace.redirect.followed", RedirectFollowed::class.java)

    /** Raised by the Auth plugin when handling an authentication challenge response. */
    @JvmField
    public val AUTH_CHALLENGED: EventDefinition<AuthChallenged> =
        EventDefinition.of("dexpace.auth.challenged", AuthChallenged::class.java)

    /** Raised by the bearer authenticator when a credential token is refreshed. */
    @JvmField
    public val CREDENTIAL_REFRESHED: EventDefinition<CredentialRefreshed> =
        EventDefinition.of("dexpace.credential.refreshed", CredentialRefreshed::class.java)

    /** Raised by the secret check when credentials or secrets are stripped for an untrusted origin. */
    @JvmField
    public val SECRET_STRIPPED: EventDefinition<SecretStripped> =
        EventDefinition.of("dexpace.secret.stripped", SecretStripped::class.java)

    /** Raised by the runtime on its own thread as a call unwinds after its call deadline expires. */
    @JvmField
    public val CALL_DEADLINE_EXCEEDED: EventDefinition<CallDeadlineExceeded> =
        EventDefinition.of("dexpace.call.deadline.exceeded", CallDeadlineExceeded::class.java)

    /** Raised by the runtime on its own thread as a call unwinds after cancellation. */
    @JvmField
    public val CALL_CANCELLED: EventDefinition<CallCancelled> =
        EventDefinition.of("dexpace.call.cancelled", CallCancelled::class.java)

    /** Raised by the RateLimit plugin when a call waits for a permit or is refused. */
    @JvmField
    public val RATE_LIMIT_WAIT: EventDefinition<RateLimitWait> =
        EventDefinition.of("dexpace.rate-limit.wait", RateLimitWait::class.java)
}
