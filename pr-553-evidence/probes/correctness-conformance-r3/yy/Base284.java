import org.dexpace.sdk.core.client.HttpClient;
import org.dexpace.sdk.core.http.pipeline.*;
import org.dexpace.sdk.core.http.pipeline.steps.*;
import org.dexpace.sdk.core.http.request.Request;
import java.io.IOException; import java.time.Duration; import java.util.concurrent.atomic.AtomicInteger;
public class Base284 { public static void main(String[] a) throws Exception {
  AtomicInteger sends = new AtomicInteger(), judged = new AtomicInteger();
  HttpClient t = r -> { throw new IOException("attempt-" + sends.incrementAndGet()); };
  HttpRetryOptions o = new HttpRetryOptions.Builder().maxRetries(3).fixedDelay(Duration.ZERO)
     .shouldRetryException(c -> { if (judged.incrementAndGet() == 2) throw new RuntimeException("predicate"); return true; }).build();
  HttpPipeline p = new HttpPipelineBuilder(t).append(new DefaultRetryStep(o)).build();
  try { p.send(Request.Companion.get("https://api.example/x")); }
  catch (Throwable e) {
    System.out.println("sends=" + sends.get() + " surfaced=" + e);
    System.out.println(" cause=" + e.getCause());
    for (Throwable s : e.getSuppressed()) System.out.println(" suppressed=" + s);
    if (e.getCause() != null) for (Throwable s : e.getCause().getSuppressed()) System.out.println(" cause.suppressed=" + s);
  }
}}
