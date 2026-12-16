package jprobe3;

import java.io.IOException;
import java.time.Duration;
import java.util.Set;
import org.dexpace.sdk.core.http.common.Headers;
import org.dexpace.sdk.core.http.pipeline.events.*;
import org.dexpace.sdk.core.http.pipeline.plugins.Monitor;
import org.dexpace.sdk.core.http.pipeline.plugins.Subscription;
import org.dexpace.sdk.core.http.request.Method;
import org.dexpace.sdk.core.instrumentation.ContextScope;
import org.dexpace.sdk.core.http.pipeline.Chain;
import org.dexpace.sdk.core.http.pipeline.Interceptor;
import org.dexpace.sdk.core.http.request.Request;
import org.dexpace.sdk.core.http.response.Response;

final class AllGetters {
    static long sink;
    static void use(Monitor m) throws Exception {
        try (Subscription s = m.subscribe(CoreEvents.CALL_STARTED, (p, id) -> { long c = p.getCallId(); String o = p.getOperationName(); Method me = p.getMethod(); String u = p.getUrl(); boolean sd = p.isSideCall(); sink += c; })) { sink++; }
        try (Subscription s = m.subscribe(CoreEvents.CALL_FINISHED, (p, id) -> { long c = p.getCallId(); String on = p.getOperationName(); Method me = p.getMethod(); String u = p.getUrl(); CallFinished.Outcome o = p.getOutcome(); Integer st = p.getStatus(); String e = p.getErrorType(); long d = p.getDurationNanos(); int at = p.getAttempts(); int h = p.getHops(); boolean sd = p.isSideCall(); sink += c + d + at + h; })) { sink++; }
        try (Subscription s = m.subscribe(CoreEvents.ATTEMPT_STARTED, (p, id) -> { long c = p.getCallId(); int at = p.getAttempt(); int h = p.getHop(); boolean r = p.isReplay(); String u = p.getUrl(); sink += c + at + h; })) { sink++; }
        try (Subscription s = m.subscribe(CoreEvents.ATTEMPT_FINISHED, (p, id) -> { long c = p.getCallId(); int at = p.getAttempt(); int h = p.getHop(); boolean r = p.isReplay(); Integer st = p.getStatus(); Headers hs = p.getHeaders(); String e = p.getErrorType(); long t = p.getTimeToHeadersNanos(); sink += c + at + h + t; })) { sink++; }
        try (Subscription s = m.subscribe(CoreEvents.RETRY_SCHEDULED, (p, id) -> { long c = p.getCallId(); String r = p.getReason(); Duration d = p.getDelay(); boolean ra = p.isRetryAfterUsed(); int n = p.getNextAttempt(); sink += c + n; })) { sink++; }
        try (Subscription s = m.subscribe(CoreEvents.REDIRECT_FOLLOWED, (p, id) -> { long c = p.getCallId(); String f = p.getFrom(); String t = p.getTo(); int st = p.getStatus(); boolean x = p.isCrossOrigin(); Set<String> rh = p.getRemovedHeaders(); sink += c + st; })) { sink++; }
        try (Subscription s = m.subscribe(CoreEvents.AUTH_CHALLENGED, (p, id) -> { long c = p.getCallId(); String sc = p.getScheme(); boolean r = p.isReplayed(); String re = p.getReason(); sink += c; })) { sink++; }
        try (Subscription s = m.subscribe(CoreEvents.CREDENTIAL_REFRESHED, (p, id) -> { long c = p.getCallId(); String sc = p.getScheme(); boolean ah = p.isAheadOfExpiry(); sink += c; })) { sink++; }
        try (Subscription s = m.subscribe(CoreEvents.SECRET_STRIPPED, (p, id) -> { long c = p.getCallId(); Set<String> hn = p.getHeaderNames(); Set<String> qn = p.getQueryParameterNames(); String o = p.getTargetOrigin(); sink += c; })) { sink++; }
        try (Subscription s = m.subscribe(CoreEvents.DEADLINE_EXCEEDED, (p, id) -> { long c = p.getCallId(); CallPhase ph = p.getPhase(); long el = p.getElapsedNanos(); sink += c + el; })) { sink++; }
        try (Subscription s = m.subscribe(CoreEvents.CALL_CANCELLED, (p, id) -> { long c = p.getCallId(); CallPhase ph = p.getPhase(); long el = p.getElapsedNanos(); sink += c + el; })) { sink++; }
        CallPhase[] phases = { CallPhase.QUEUED, CallPhase.HANDLER, CallPhase.TRANSPORT, CallPhase.WAIT };
        CallFinished.Outcome[] outcomes = { CallFinished.Outcome.SUCCESS, CallFinished.Outcome.FAILURE, CallFinished.Outcome.CANCELLED, CallFinished.Outcome.DEADLINE_EXCEEDED };
        sink += phases.length + outcomes.length;
    }
    // A body doing I/O inside a restored context: the scope's close() throws no checked exception, so only IOException is declared.
    static final Interceptor RESTORING = (Request request, Chain chain) -> {
        try (ContextScope scope = chain.getCall().getContext().restore()) {
            Response r = chain.proceed(request);
            sink += scope.hashCode();
            return r;
        }
    };
    static Response direct(Chain chain, Request request) throws IOException {
        try (ContextScope scope = chain.getCall().getContext().restore()) {
            sink += scope.hashCode();
            return chain.proceed(request);
        }
    }
}
