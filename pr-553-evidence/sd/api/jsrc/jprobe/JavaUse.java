package jprobe;

import java.io.IOException;
import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import org.dexpace.sdk.core.http.request.Request;
import org.dexpace.sdk.core.http.response.Response;
import probe.auth.Authenticator;
import probe.auth.SecurityRequirement;
import probe.client.Call;
import probe.client.HttpClient;
import probe.client.Sender;
import probe.events.CoreEvents;
import probe.http.pipeline.HttpPipelineBuilder;
import probe.http.pipeline.HttpPlugin;
import probe.http.pipeline.Order;
import probe.http.pipeline.Position;
import probe.http.pipeline.plugins.Logging;
import probe.http.pipeline.plugins.Monitor;
import probe.http.pipeline.plugins.Retry;
import probe.http.pipeline.plugins.Subscription;
import probe.http.request.RequestOptions;
import probe.http.response.PeekedResponse;
import probe.http.response.ResponseBuffering;

public final class JavaUse {
    static final class AcmeRateLimit implements HttpPlugin {
        @Override public String getId() { return "acme.ratelimit"; }
        @Override public void install(HttpPipelineBuilder builder) {
            builder.onRequest(Position.ATTEMPT, (request, call) -> request)
                   .intercept(Position.CALL, Order.before("dexpace.idempotency").andAfter("acme.tracing"),
                              (request, chain) -> chain.proceed(request))
                   .onFailure(Position.CALL, (error, call) -> error);
        }
    }

    static final class Signer implements Authenticator {
        @Override public String getScheme() { return "hmac"; }
        @Override public Request authenticate(Request request, Call call, List<String> scopes) { return request; }
    }

    static void use(Request request, Response response, Executor executor) throws IOException {
        HttpClient transport = (req, call) -> { throw new IOException("x"); };
        Sender bare = Sender.of(transport);
        Sender custom = (req, opts) -> transport.execute(req);
        Response r = bare.send(request);
        CompletableFuture<Response> f = bare.sendAsync(request, RequestOptions.EMPTY, executor);
        CompletableFuture<String> g = bare.sendAsync(request, resp -> "x", RequestOptions.EMPTY, executor);
        Call none = Call.NONE;
        Retry retry = Retry.builder().maxRetries(3).maxWait(Duration.ofSeconds(60))
            .retryIf(ctx -> ctx.getResponse() != null).delay(ctx -> null).build();
        Logging logging = Logging.builder().level(probe.http.pipeline.plugins.HttpLogLevel.HEADERS).build();
        RequestOptions options = RequestOptions.builder().timeout(Duration.ofSeconds(5))
            .attribute(Logging.LEVEL, probe.http.pipeline.plugins.HttpLogLevel.NONE)
            .security(SecurityRequirement.of("oauth", "read")).build();
        Monitor monitor = Monitor.create();
        try (Subscription s = monitor.subscribe(CoreEvents.RETRY_SCHEDULED, (payload, callId) -> payload.getDelay())) {
            // no checked exception from close()
        }
        Response copy = ResponseBuffering.buffered(response, 1024L);
        PeekedResponse peeked = ResponseBuffering.peek(response, 1024L);
        probe.http.pipeline.HttpPipeline p = probe.http.pipeline.HttpPipeline.builder(transport)
            .install(new AcmeRateLimit()).install(retry).install(logging)
            .install(probe.http.pipeline.plugins.Redirect.builder().maxHops(5).shouldRedirect(ctx -> !ctx.getCrossOrigin()).build())
            .install(probe.http.pipeline.plugins.Idempotency.builder().keyGenerator(() -> "k").build())
            .install(probe.http.pipeline.plugins.SetDate.create())
            .trustOrigin("https://eu.api.example.com").secretHeader(org.dexpace.sdk.core.http.common.HttpHeaderName.fromString("X-Api-Key"))
            .executor(executor).build();
        CompletableFuture<Response> h = p.sendAsync(request); // inherited default overload
        probe.pagination.AsyncPaginator<String> pages = new probe.pagination.AsyncPaginator<>(p, request, (resp, req) -> null);
        HttpClient nested = p.asTransport();
        String d = p.describe();
        probe.client.TimedWait w = remaining -> true;
    }
}
