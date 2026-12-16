import org.dexpace.sdk.core.auth.*;
import org.dexpace.sdk.core.http.pipeline.*;
import org.dexpace.sdk.core.http.pipeline.plugins.*;
import org.dexpace.sdk.core.http.request.*;
import org.dexpace.sdk.core.http.response.exception.DeadlineExceededException;
import org.dexpace.sdk.core.instrumentation.*;
import org.dexpace.sdk.core.generics.Builder;
import java.io.IOException;
import java.util.Arrays;
class Fix {
    IOException a() { return new DeadlineExceededException("only message"); }
    FailureHook fh() { return (e, c) -> { throw new IOException("replace"); }; }
    TokenRequest tr() { return TokenRequest.of(Arrays.asList("read")); }
    boolean eq() { return TokenRequest.of(Arrays.asList("a")).equals(TokenRequest.of(Arrays.asList("a"))); }
    void scope(Restorer r) { try (ContextScope s = r.restore()) { s.hashCode(); } }
    ContextPropagator p() { return () -> () -> () -> { }; }
    Builder<Retry> rb() { return Retry.builder(); }
    Retry derived(Retry r) { return r.newBuilder().maxRetries(5).build(); }
    Builder<RequestOptions> ob() { return new RequestOptions.Builder(RequestOptions.EMPTY); }
    Builder<HttpPipeline> pb(org.dexpace.sdk.core.client.HttpClient t) { return HttpPipeline.builder(t); }
    Span sp(Tracer t) { return t.startSpan("x"); }
}
