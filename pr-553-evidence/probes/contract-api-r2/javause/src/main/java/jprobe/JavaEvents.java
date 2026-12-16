package jprobe;

import org.dexpace.sdk.core.http.common.Headers;
import org.dexpace.sdk.core.http.pipeline.events.*;
import org.dexpace.sdk.core.http.pipeline.plugins.Monitor;
import org.dexpace.sdk.core.http.pipeline.plugins.Subscription;
import org.dexpace.sdk.core.http.request.Method;
import java.util.Set;

final class JavaEvents {
    static void use(Monitor m) {
        Subscription a = m.subscribe(CoreEvents.CALL_STARTED, (p, id) -> { long c = p.getCallId(); String o = p.getOperationName(); Method me = p.getMethod(); String u = p.getUrl(); boolean s = p.getSide(); });
        Subscription b = m.subscribe(CoreEvents.CALL_FINISHED, (p, id) -> { CallFinished.Outcome o = p.getOutcome(); Integer st = p.getStatus(); String e = p.getErrorType(); long d = p.getDurationNanos(); int at = p.getAttempts(); int h = p.getHops(); boolean s = p.getSide(); if (o == CallFinished.Outcome.DEADLINE_EXCEEDED) { } });
        Subscription c = m.subscribe(CoreEvents.ATTEMPT_STARTED, (p, id) -> { int at = p.getAttempt(); int h = p.getHop(); boolean r = p.getReplay(); String u = p.getUrl(); });
        Subscription d = m.subscribe(CoreEvents.ATTEMPT_FINISHED, (p, id) -> { Integer st = p.getStatus(); Headers hs = p.getHeaders(); String e = p.getErrorType(); long t = p.getTimeToHeadersNanos(); });
        Subscription e = m.subscribe(CoreEvents.REDIRECT_FOLLOWED, (p, id) -> { String f = p.getFrom(); String t = p.getTo(); int st = p.getStatus(); boolean x = p.getCrossOrigin(); Set<String> rh = p.getRemovedHeaders(); });
        Subscription f = m.subscribe(CoreEvents.AUTH_CHALLENGED, (p, id) -> { String s = p.getScheme(); boolean r = p.getReplayed(); String re = p.getReason(); });
        Subscription g = m.subscribe(CoreEvents.CREDENTIAL_REFRESHED, (p, id) -> { boolean ah = p.getAhead(); });
        Subscription h = m.subscribe(CoreEvents.SECRET_STRIPPED, (p, id) -> { Set<String> hn = p.getHeaderNames(); Set<String> qn = p.getQueryParameterNames(); String o = p.getTargetOrigin(); });
        Subscription i = m.subscribe(CoreEvents.DEADLINE_EXCEEDED, (p, id) -> { CallPhase ph = p.getPhase(); long el = p.getElapsedNanos(); });
        Subscription j = m.subscribe(CoreEvents.CALL_CANCELLED, (p, id) -> { CallPhase ph = p.getPhase(); });
    }
}
