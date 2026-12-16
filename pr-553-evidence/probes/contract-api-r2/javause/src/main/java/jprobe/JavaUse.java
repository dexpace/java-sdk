package jprobe;

import io.netty.util.concurrent.EventExecutor;
import org.dexpace.sdk.async.netty.NettyAdapters;
import org.dexpace.sdk.async.reactor.ReactorAdapters;
import org.dexpace.sdk.core.auth.*;
import org.dexpace.sdk.core.client.*;
import org.dexpace.sdk.core.http.common.HttpHeaderName;
import org.dexpace.sdk.core.http.pipeline.*;
import org.dexpace.sdk.core.http.pipeline.events.*;
import org.dexpace.sdk.core.http.pipeline.plugins.*;
import org.dexpace.sdk.core.http.request.*;
import org.dexpace.sdk.core.http.response.*;
import org.dexpace.sdk.core.http.response.exception.DeadlineExceededException;
import org.dexpace.sdk.core.instrumentation.*;
import org.dexpace.sdk.core.pagination.*;
import java.io.IOException;
import java.time.Duration;
import java.util.Arrays;
import java.util.Collections;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

public final class JavaUse {
    static final class AcmePlugin implements HttpPlugin {
        @Override public String getId() { return "acme.trace"; }
        @Override public void install(HttpPipeline.Builder b) {
            b.onRequest(Position.CALL, (req, call) -> req)
             .onRequest(Position.ATTEMPT, Order.before(Retry.ID).andAfter(Auth.ID), (req, call) -> req)
             .onResponse(Position.CALL, (resp, call) -> resp)
             .onFailure(Position.CALL, (err, call) -> err)
             .intercept(Position.ATTEMPT, Order.NONE, (req, chain) -> chain.with(Logging.LEVEL, HttpLogLevel.HEADERS).proceed(req))
             .secretHeader(HttpHeaderName.fromString("X-Acme"))
             .secretQueryParameter("sig")
             .propagate(() -> () -> () -> { });
        }
    }
    static final class Signer implements Authenticator {
        @Override public String getScheme() { return "hmac"; }
        @Override public Request authenticate(Request r, Call call, java.util.List<String> scopes) throws IOException { return r; }
    }
    static final class Sink implements EventSink {
        @Override public boolean observes(EventDefinition<?> d) { return true; }
        @Override public <T> void accept(EventDefinition<T> d, T payload, long callId) { }
    }

    static void use(Request req, Response resp, EventExecutor loop, Tracer tracer, PaginationStrategy<String> strategy) throws Exception {
        HttpTransport transport = (r, call) -> { TransportFailures.checkBeforeSend(call); return resp; };
        Response r0 = transport.execute(req);
        CompletionStage<Response> none = transport.executeAsync(req, Call.NONE);
        transport.close();
        Sender empty = Sender.of(transport);
        Sender lambda = (r, opts) -> resp;
        RequestOptions opts = RequestOptions.builder().timeout(Duration.ofSeconds(1)).attemptTimeout(Duration.ofMillis(200))
            .maxRetries(2).operationName("op").security(SecurityRequirement.of("oauth", "read"))
            .attribute(Logging.LEVEL, HttpLogLevel.HEADERS).build();
        RequestOptions o2 = opts.newBuilder().build();
        AttributeKey<String> k = AttributeKey.of("acme.k", String.class);
        String v = opts.attribute(k);
        Monitor monitor = Monitor.create();
        HttpPipeline p = HttpPipeline.builder(transport)
            .install(Redirect.builder().maxHops(3).shouldRedirect(ctx -> ctx.getCall().getHop() < 2).build())
            .install(Retry.builder().maxRetries(2).retryIf(Retry.defaultRetryIf()).delay(ctx -> null).maxWait(Duration.ofSeconds(60)).build())
            .install(Auth.builder().authenticator(ApiKeyAuthenticator.header("key", HttpHeaderName.fromString("X-Api-Key"), "v"))
                .authenticator(new Signer()).authenticator(new HttpBasicAuthenticator("basic", "u", "p"))
                .authenticator(new HttpBearerAuthenticator("bearer", (tr, s) -> null))
                .authenticator(new HttpBearerAuthenticator("bearer2", (tr, s) -> null, Duration.ofSeconds(10)))
                .defaultSecurity(SecurityRequirement.ANONYMOUS.or(SecurityRequirement.builder().alternative(Collections.emptyMap()).build())).build())
            .install(Logging.builder().level(HttpLogLevel.BODY_AND_HEADERS).tracer(tracer).build())
            .install(Idempotency.builder().keyGenerator(() -> "k").build())
            .install(UserAgent.builder().mode(UserAgent.Mode.APPEND).addToken("acme/1").build())
            .install(SetDate.create()).install(ThrowOnHttpError.create()).install(monitor).install(new AcmePlugin())
            .remove(SetDate.ID)
            .defaults(opts).executor(Runnable::run).trustOrigin("https://b.example").eventSink(new Sink())
            .build();
        Response r1 = p.send(req);
        Response r2 = p.send(req, opts);
        CompletableFuture<Response> f1 = p.sendAsync(req);
        CompletableFuture<Response> f2 = p.sendAsync(req, opts);
        CompletableFuture<Response> f3 = p.sendAsync(req, opts, Runnable::run);
        CompletableFuture<Integer> f4 = p.sendAsync(req, x -> x.hashCode());
        CompletableFuture<Integer> f5 = p.sendAsync(req, x -> x.hashCode(), opts);
        CompletableFuture<Integer> f6 = p.sendAsync(req, x -> x.hashCode(), opts, Runnable::run);
        HttpTransport nested = p.asTransport();
        String d = p.describe();
        HttpPipeline.Builder again = p.newBuilder();
        try (Subscription s = monitor.subscribe(CoreEvents.RETRY_SCHEDULED, (payload, callId) -> payload.getDelay())) { }
        Call call = Call.NONE;
        boolean c = call.isCancelled(); long id = call.getId(); int a = call.getAttempt(); Duration rem = call.remaining();
        try (ContextScope cs = call.getContext().restore()) { System.out.write(1); }
        call.sleep(Duration.ZERO);
        call.awaitUntil(remaining -> true);
        Integer forked = call.await(call.fork(() -> 1));
        call.onAbort(() -> { });
        if (call.isObserved(CoreEvents.RETRY_SCHEDULED)) { }
        IOException classified = TransportFailures.classify(new IOException(), call);
        Paginator<String> pg = new Paginator<>(p, req, strategy);
        AsyncPaginator<String> apg = new AsyncPaginator<>(p, req, strategy, 10L, RequestOptions.EMPTY, Runnable::run);
        apg.forEachAsync(System.out::println);
        Response buffered = ResponseExtensions.buffered(resp, 1024L);
        byte[] preview = ResponseExtensions.peek(resp, 1024L).preview();
        TokenRequest tr = TokenRequest.of(Arrays.asList("read"));
        reactor.core.publisher.Mono<Response> m = ReactorAdapters.sendMono(p, req);
        reactor.core.publisher.Flux<org.dexpace.sdk.core.http.sse.ServerSentEvent> fx = ReactorAdapters.serverSentEvents(p, req);
        io.netty.util.concurrent.Future<Response> nf = NettyAdapters.sendNetty(p, req, loop);
        Span sp = tracer.startSpan("x");
        IOException dl = new DeadlineExceededException("deadline", null);
    }
    private JavaUse() { }
}
