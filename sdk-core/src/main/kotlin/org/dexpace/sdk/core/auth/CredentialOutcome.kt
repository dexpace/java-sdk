/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.auth

import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.response.Response

/**
 * Internal callback implemented by authenticators (such as [HttpDigestAuthenticator]) that track
 * whether an origin accepted a credential sent for a realm (AUTH-47).
 */
internal interface CredentialOutcome {
    /**
     * Notifies this authenticator of [response] for [sent].
     *
     * @param sent the request as left by this authenticator for the exchange that produced [response].
     * @param response the server's response.
     * @param isReplay `true` when [response] answered a 401 challenge replay, `false` when it
     *   answered the initial request.
     */
    @JvmSynthetic
    fun onOutcome(
        sent: Request,
        response: Response,
        isReplay: Boolean,
    )
}
