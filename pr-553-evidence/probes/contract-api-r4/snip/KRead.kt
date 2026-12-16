package snip
import org.dexpace.sdk.core.http.pipeline.events.CoreEvents
import org.dexpace.sdk.core.http.pipeline.plugins.Monitor
import org.dexpace.sdk.core.http.pipeline.plugins.Redirect
import org.dexpace.sdk.core.http.pipeline.plugins.RedirectPredicate
internal fun kread(m: Monitor): Redirect {
    m.subscribe(CoreEvents.CALL_STARTED) { p, _ -> check(p.isSideCall || !p.isSideCall) }.use { }
    m.subscribe(CoreEvents.CREDENTIAL_REFRESHED) { p, _ -> check(p.isAheadOfExpiry || true) }.use { }
    return Redirect.builder().shouldRedirect(RedirectPredicate { ctx -> !ctx.isCrossOrigin }).build()
}
