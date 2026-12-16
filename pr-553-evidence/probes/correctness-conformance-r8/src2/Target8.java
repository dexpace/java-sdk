import mockwebserver3.*;
import java.util.concurrent.TimeUnit;
import org.dexpace.sdk.core.http.request.Request;
import org.dexpace.sdk.core.http.response.Response;
import org.dexpace.sdk.transport.jdkhttp.JdkHttpTransport;
public class Target8 { public static void main(String[] a) throws Exception {
  MockWebServer s = new MockWebServer(); s.start();
  s.enqueue(new MockResponse.Builder().code(200).build());
  try (Response r = JdkHttpTransport.builder().build().execute(Request.Companion.get("http://localhost:" + s.getPort() + "/v1/../v2"))) { }
  RecordedRequest rr = s.takeRequest(2, TimeUnit.SECONDS);
  System.out.println("target=" + rr.getTarget() + " url=" + rr.getUrl());
  s.close(); System.exit(0);
}}
