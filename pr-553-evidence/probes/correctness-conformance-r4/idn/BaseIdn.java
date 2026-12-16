import org.dexpace.sdk.core.client.HttpClient;
import org.dexpace.sdk.core.auth.KeyCredential;
import org.dexpace.sdk.core.http.pipeline.*;
import org.dexpace.sdk.core.http.pipeline.steps.*;
import org.dexpace.sdk.core.http.request.Request;
import org.dexpace.sdk.core.http.response.Response;
import java.util.concurrent.atomic.AtomicReference;
public class BaseIdn { public static void main(String[] a) throws Exception {
  AtomicReference<Request> seen = new AtomicReference<>();
  HttpClient t = r -> { seen.set(r); throw new java.io.IOException("stop"); };
  HttpPipeline p = new HttpPipelineBuilder(t).append(new KeyCredentialAuthStep(new KeyCredential("secret-key"))).build();
  for (String u : new String[]{"https://bücher.example/x", "https://api.example/x"}) {
    seen.set(null);
    try { p.send(Request.Companion.get(u)); } catch (Exception e) { }
    Request r = seen.get();
    System.out.println(u + " -> host=" + (r == null ? "none" : r.getUrl().getHost()) + " Authorization=" + (r == null ? "-" : r.getHeaders().get("Authorization")));
  }
}}
