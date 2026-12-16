package jprobe4;

import java.net.URL;
import java.time.Duration;
import java.util.Set;
import org.dexpace.sdk.core.client.Call;
import org.dexpace.sdk.core.http.common.Headers;
import org.dexpace.sdk.core.http.pipeline.events.AttemptFinished;
import org.dexpace.sdk.core.http.pipeline.events.AttemptStarted;
import org.dexpace.sdk.core.http.pipeline.events.AuthChallenged;
import org.dexpace.sdk.core.http.pipeline.events.CallCancelled;
import org.dexpace.sdk.core.http.pipeline.events.CallFinished;
import org.dexpace.sdk.core.http.pipeline.events.CallPhase;
import org.dexpace.sdk.core.http.pipeline.events.CallStarted;
import org.dexpace.sdk.core.http.pipeline.events.CoreEvents;
import org.dexpace.sdk.core.http.pipeline.events.CredentialRefreshed;
import org.dexpace.sdk.core.http.pipeline.events.DeadlineExceeded;
import org.dexpace.sdk.core.http.pipeline.events.EventDefinition;
import org.dexpace.sdk.core.http.pipeline.events.EventSink;
import org.dexpace.sdk.core.http.pipeline.events.RedirectFollowed;
import org.dexpace.sdk.core.http.pipeline.events.RetryScheduled;
import org.dexpace.sdk.core.http.pipeline.events.SecretStripped;
import org.dexpace.sdk.core.http.pipeline.plugins.EventHandler;
import org.dexpace.sdk.core.http.pipeline.plugins.Monitor;
import org.dexpace.sdk.core.http.pipeline.plugins.Redirect;
import org.dexpace.sdk.core.http.pipeline.plugins.RedirectContext;
import org.dexpace.sdk.core.http.pipeline.plugins.RedirectPredicate;
import org.dexpace.sdk.core.http.pipeline.plugins.Subscription;
import org.dexpace.sdk.core.http.request.Method;
import org.dexpace.sdk.core.http.request.Request;
import org.dexpace.sdk.core.http.response.Response;

/** Written fresh against the design's 6.8/6.9 blocks as they stand: every getter, typed as Java sees it. */
final class R4Getters {
    static long n;

    // Each handler declared as a named EventHandler<T> so its payload type is checked, not inferred.
    static final EventHandler<CallStarted> CS = (p, id) -> {
        long c = p.getCallId(); String o = p.getOperationName(); Method m = p.getMethod(); String u = p.getUrl();
        boolean s = p.isSideCall(); n += c + (s ? 1 : 0);
    };
    static final EventHandler<CallFinished> CF = (p, id) -> {
        long c = p.getCallId(); String o = p.getOperationName(); Method m = p.getMethod(); String u = p.getUrl();
        CallFinished.Outcome out = p.getOutcome(); Integer st = p.getStatus(); String e = p.getErrorType();
        long d = p.getDurationNanos(); int a = p.getAttempts(); int h = p.getHops(); boolean s = p.isSideCall();
        n += c + d + a + h + (s ? 1 : 0);
    };
    static final EventHandler<AttemptStarted> AS = (p, id) -> {
        long c = p.getCallId(); int a = p.getAttempt(); int h = p.getHop(); boolean r = p.isReplay(); String u = p.getUrl();
        n += c + a + h + (r ? 1 : 0);
    };
    static final EventHandler<AttemptFinished> AF = (p, id) -> {
        long c = p.getCallId(); int a = p.getAttempt(); int h = p.getHop(); boolean r = p.isReplay();
        Integer st = p.getStatus(); Headers hs = p.getHeaders(); String e = p.getErrorType(); long t = p.getTimeToHeadersNanos();
        n += c + a + h + t + (r ? 1 : 0);
    };
    static final EventHandler<RetryScheduled> RS = (p, id) -> {
        long c = p.getCallId(); String r = p.getReason(); Duration d = p.getDelay(); boolean ra = p.isRetryAfterUsed();
        int na = p.getNextAttempt(); n += c + na + (ra ? 1 : 0);
    };
    static final EventHandler<RedirectFollowed> RF = (p, id) -> {
        long c = p.getCallId(); String f = p.getFrom(); String t = p.getTo(); int st = p.getStatus();
        boolean x = p.isCrossOrigin(); Set<String> rh = p.getRemovedHeaders(); n += c + st + (x ? 1 : 0);
    };
    static final EventHandler<AuthChallenged> AC = (p, id) -> {
        long c = p.getCallId(); String s = p.getScheme(); boolean r = p.isReplayed(); String re = p.getReason();
        n += c + (r ? 1 : 0);
    };
    static final EventHandler<CredentialRefreshed> CR = (p, id) -> {
        long c = p.getCallId(); String s = p.getScheme(); boolean a = p.isAheadOfExpiry(); n += c + (a ? 1 : 0);
    };
    static final EventHandler<SecretStripped> SS = (p, id) -> {
        long c = p.getCallId(); Set<String> h = p.getHeaderNames(); Set<String> q = p.getQueryParameterNames();
        String o = p.getTargetOrigin(); n += c;
    };
    static final EventHandler<DeadlineExceeded> DE = (p, id) -> {
        long c = p.getCallId(); CallPhase ph = p.getPhase(); long e = p.getElapsedNanos(); n += c + e;
    };
    static final EventHandler<CallCancelled> CC = (p, id) -> {
        long c = p.getCallId(); CallPhase ph = p.getPhase(); long e = p.getElapsedNanos(); n += c + e;
    };

    static void subscribeAll(Monitor m) {
        try (Subscription a = m.subscribe(CoreEvents.CALL_STARTED, CS);
             Subscription b = m.subscribe(CoreEvents.CALL_FINISHED, CF);
             Subscription c = m.subscribe(CoreEvents.ATTEMPT_STARTED, AS);
             Subscription d = m.subscribe(CoreEvents.ATTEMPT_FINISHED, AF);
             Subscription e = m.subscribe(CoreEvents.RETRY_SCHEDULED, RS);
             Subscription f = m.subscribe(CoreEvents.REDIRECT_FOLLOWED, RF);
             Subscription g = m.subscribe(CoreEvents.AUTH_CHALLENGED, AC);
             Subscription h = m.subscribe(CoreEvents.CREDENTIAL_REFRESHED, CR);
             Subscription i = m.subscribe(CoreEvents.SECRET_STRIPPED, SS);
             Subscription j = m.subscribe(CoreEvents.DEADLINE_EXCEEDED, DE);
             Subscription k = m.subscribe(CoreEvents.CALL_CANCELLED, CC)) {
            n++;
        }
    }

    // A raw sink, the other route to the payloads.
    static final EventSink SINK = new EventSink() {
        @Override public boolean observes(EventDefinition<?> definition) { return definition == CoreEvents.REDIRECT_FOLLOWED; }
        @Override public <T> void accept(EventDefinition<T> definition, T payload, long callId) {
            if (payload instanceof RedirectFollowed) n += ((RedirectFollowed) payload).isCrossOrigin() ? 1 : 0;
        }
    };

    // RedirectContext's renamed flag from a Java predicate, and Redirect's builder taking it.
    static final RedirectPredicate SAME_ORIGIN_ONLY = ctx -> {
        Request r = ctx.getRequest(); Response resp = ctx.getResponse(); URL l = ctx.getLocation(); Call call = ctx.getCall();
        return !ctx.isCrossOrigin();
    };
    static Redirect redirect() { return Redirect.builder().shouldRedirect(SAME_ORIGIN_ONLY).build(); }
}
