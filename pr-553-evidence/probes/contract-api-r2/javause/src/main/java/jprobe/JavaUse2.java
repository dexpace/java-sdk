package jprobe;

import mockwebserver3.MockWebServer;
import org.dexpace.sdk.async.coroutines.Coroutines;
import org.dexpace.sdk.core.auth.*;
import org.dexpace.sdk.core.client.*;
import org.dexpace.sdk.core.config.Configuration;
import org.dexpace.sdk.core.http.common.HttpHeaderName;
import org.dexpace.sdk.core.http.pipeline.*;
import org.dexpace.sdk.core.http.pipeline.events.*;
import org.dexpace.sdk.core.http.pipeline.plugins.*;
import org.dexpace.sdk.core.http.request.*;
import org.dexpace.sdk.core.http.response.*;
import org.dexpace.sdk.core.http.response.exception.DeadlineExceededException;
import org.dexpace.sdk.core.http.sse.ServerSentEvent;
import org.dexpace.sdk.core.http.sse.ServerSentEvents;
import org.dexpace.sdk.core.instrumentation.*;
import org.dexpace.sdk.core.io.BufferedSource;
import org.dexpace.sdk.core.pagination.*;
import org.dexpace.sdk.core.serde.JsonField;
import org.dexpace.sdk.core.serde.Tristate;
import org.dexpace.sdk.instrumentation.otel.OpenTelemetryTracing;
import org.dexpace.sdk.plugin.testing.*;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.InetSocketAddress;
import java.net.ProxySelector;
import java.net.URL;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;

public final class JavaUse2 {
    static final class JSpan implements Span {
        @Override public boolean isRecording() { return false; }
        @Override public String getTraceId() { return "0"; }
        @Override public String getSpanId() { return "0"; }
        @Override public Span setAttribute(String key, Object value) { return this; }
        @Override public Span setError(String errorType) { return this; }
        @Override public TracingScope makeCurrent() { return () -> { }; }
        @Override public void end() { }
        @Override public void end(Throwable throwable) { }
    }
    static final class JTracer implements Tracer {
        @Override public Span startSpan(String name, Map<String, ?> attributes) { return new JSpan(); }
    }
    static final class JPluginContract extends HttpPluginContract {
        @Override protected HttpPlugin plugin() { return SetDate.create(); }
        @Override protected Request request() { return super.request(); }
        @Override protected Map<String, Route> routes() { return Collections.singletonMap("direct", (p, r, o) -> p.sendAsync(r, o, Runnable::run)); }
        @Override protected void script(PluginHarness h) { h.getTransport().hashCode(); }
    }
    static final class JTransportContract extends HttpTransportContract {
        @Override protected HttpTransport managedTransport(Duration readTimeout) { MockWebServer s = getServer(); return (r, c) -> null; }
        @Override protected HttpTransport byoTransport() { return (r, c) -> null; }
        @Override protected int deliveriesOnDroppedConnection(Method method) { return 1; }
    }

    static void use(Request req, Response resp, BufferedSource src, HttpPipeline p, Chain chain, RetryContext rc, RedirectContext dc,
                    RetryScheduled rs, Configuration cfg, io.opentelemetry.api.trace.Tracer otel) throws Exception {
        // §6.1
        java.util.concurrent.Executor e = p.executor(); HttpLogLevel ll = HttpLogLevel.fromConfiguration("K", cfg); HttpLogLevel ll2 = HttpLogLevel.fromConfiguration("K", cfg, HttpLogLevel.NONE);
        Call call = Call.NONE;
        RequestOptions o = call.getOptions(); int hop = call.getHop(); Sender side = call.getSideSender();
        Response sent = call.send(req);
        call.emit(CoreEvents.RETRY_SCHEDULED, rs);
        String n = AttributeKey.of("k", String.class).getName(); Class<String> t = AttributeKey.of("k", String.class).getType();
        Duration d1 = o.getTimeout(); Duration d2 = o.getAttemptTimeout(); Integer mr = o.getMaxRetries();
        SecurityRequirement sr = o.getSecurity(); String op = o.getOperationName();
        RequestOptions o3 = new RequestOptions.Builder().timeoutFrom(cfg, "T").attemptTimeoutFrom(cfg, "A").maxRetriesFrom(cfg, "R").build();
        RequestOptions o4 = new RequestOptions.Builder(RequestOptions.EMPTY).build();
        Call cc = chain.getCall(); String av = chain.attribute(AttributeKey.of("k", String.class));
        ContextPropagator prop = () -> () -> () -> { };
        try (ContextScope scope = prop.capture().restore()) { }
        // §6.3
        try { throw new InterruptedException(); } catch (InterruptedException ie) { InterruptedIOException iio = TransportFailures.interrupted(ie, call); }
        // §6.4
        Order ord = Order.after("a").andBefore("b"); Order none = Order.NONE;
        HttpPipeline.Builder b = HttpPipeline.builder((r, c) -> resp)
            .scheduler(Executors.newSingleThreadScheduledExecutor()).clock(null)
            .onResponse(Position.ATTEMPT, Order.NONE, (rr, c) -> rr).onFailure(Position.ATTEMPT, (er, c) -> er)
            .intercept(Position.CALL, (r, ch) -> ch.proceed(r));
        // §6.8
        Redirect red = Redirect.builder().allowedMethods(EnumSet.of(Method.GET)).locationHeader(HttpHeaderName.LOCATION).follow303(true)
            .allowSchemeDowngrade(false).shouldRedirect(null).build();
        Redirect red2 = red.newBuilder().build(); String rid = Redirect.ID;
        Request dreq = dc.getRequest(); Response dresp = dc.getResponse(); URL loc = dc.getLocation(); boolean xo = dc.getCrossOrigin(); Call dcall = dc.getCall();
        Retry retry = Retry.builder().baseDelay(Duration.ofMillis(200)).maxDelay(Duration.ofSeconds(8)).fixedDelay(null)
            .retryAfterHeaders(Arrays.asList(HttpHeaderName.RETRY_AFTER)).idempotencyHeader(HttpHeaderName.fromString("Idempotency-Key"))
            .attemptHeader(null).build();
        Retry retry2 = retry.newBuilder().build();
        Request rreq = rc.getRequest(); Call rcall = rc.getCall(); Response rresp = rc.getResponse(); IOException rerr = rc.getError(); Duration ra = rc.getRetryAfter();
        Auth auth = Auth.builder().build(); Auth auth2 = auth.newBuilder().build();
        Logging lg = Logging.builder().allowedHeaderNames(Collections.singleton(HttpHeaderName.CONTENT_TYPE)).allowedQueryParamNames(Collections.singleton("q"))
            .redactedHeaderNamesLogged(true).bodyPreviewMaxBytes(8192).readAheadPreview(false).tracer(new JTracer()).build();
        Logging lg2 = lg.newBuilder().build(); String lid = Logging.ID;
        Idempotency idem = Idempotency.builder().header(HttpHeaderName.fromString("Idempotency-Key")).methods(EnumSet.of(Method.POST)).respectExisting(true).build();
        Idempotency idem2 = idem.newBuilder().build();
        UserAgent ua = UserAgent.builder().headerName(HttpHeaderName.USER_AGENT).build(); UserAgent ua2 = ua.newBuilder().build();
        List<Map<String, List<String>>> alts = SecurityRequirement.ANONYMOUS.getAlternatives();
        SecurityRequirement sr2 = SecurityRequirement.ANONYMOUS.newBuilder().build();
        List<String> scopes = TokenRequest.of(Arrays.asList("a")).getScopes();
        Authenticator q = ApiKeyAuthenticator.query("k", "api_key", "v"); Authenticator ck = ApiKeyAuthenticator.cookie("k", "sid", "v");
        // §6.9
        EventDefinition<String> ed = EventDefinition.of("acme.x", String.class); String en = ed.getName(); Class<String> ept = ed.getPayloadType();
        long cid = rs.getCallId(); String reason = rs.getReason(); boolean rau = rs.getRetryAfterUsed(); int next = rs.getNextAttempt();
        String mid = Monitor.ID;
        // §6.10
        AsyncPaginator<String> apg = new AsyncPaginator<>(p, req, null);
        CompletableFuture<List<String>> all = apg.collectAllAsync();
        CompletableFuture<Void> pages = apg.forEachPageAsync(page -> { });
        Paginator<String> pg = new Paginator<>(p, req, null, 5L, RequestOptions.EMPTY);
        // §6.12
        kotlinx.coroutines.flow.Flow<ServerSentEvent> flow = Coroutines.serverSentEvents(p, req, RequestOptions.EMPTY);
        // §6.13, §6.14
        Response pr = ResponseExtensions.peek(resp, 10L).getResponse();
        DeadlineExceededException dee = new DeadlineExceededException("x"); boolean retryable = dee.isRetryable();
        // SD-101
        int f1 = Tristate.<String>absent().fold(() -> 0, () -> 1, s -> s.length());
        int f2 = JsonField.<String>missing().fold(() -> 0, () -> 1, s -> s.length(), raw -> 2);
        ProxyOptions px = ProxyOptions.builder().type(ProxyOptions.Type.HTTP).address(new InetSocketAddress("p", 8080))
            .nonProxyHosts(Collections.<String>emptyList()).username(null).password(null).challengeHandler(null).bypassAllHosts(false).build();
        ProxyOptions px2 = px.newBuilder().build(); ProxySelector sel = px.toProxySelector(); ProxyOptions env = ProxyOptions.fromEnvironment();
        ProxyOptions fc = ProxyOptions.fromConfiguration(cfg); boolean by = px.bypassesProxy("h");
        ClientLogger lg1 = new ClientLogger(JavaUse2.class); ClientLogger lgn = new ClientLogger("name");
        BearerToken bt = new BearerToken("t", Instant.EPOCH); boolean exp = bt.isExpiredAt(Instant.EPOCH);
        AuthorizationHeader ah = new AuthorizationHeader("Authorization", "v"); AuthenticateChallenge ac = new AuthenticateChallenge("Basic", Collections.<String, String>emptyMap());
        CursorResult<String> cr = new CursorResult<>(Collections.<String>emptyList(), null);
        Iterable<ServerSentEvent> evs = ServerSentEvents.readServerSentEventsAsIterable(src);
        // SD-102
        Tracer jt = new JTracer(); Span sp = jt.startSpan("x"); String tid = sp.getTraceId(); String sid = sp.getSpanId();
        Span noop = Span.NOOP; TracingScope ts = SpanExtensions.makeCurrentWithLoggingContext(noop);
        Tracer ot = OpenTelemetryTracing.tracer(otel);
        // kit
        try (PluginHarness h = new PluginHarness()) {
            HttpPipeline hp = h.pipeline(SetDate.create()).build();
            h.assertEveryResponseClosedOnce();
            Route route = (pl, r, op2) -> pl.sendAsync(r, op2, Runnable::run);
        }
    }
    private JavaUse2() { }
}
