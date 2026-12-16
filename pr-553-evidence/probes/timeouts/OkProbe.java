import okhttp3.*;
import java.io.InputStream;
import java.util.concurrent.TimeUnit;
public final class OkProbe {
    public static void main(String[] a) throws Exception {
        var server = SlowBodyServer.start();
        OkHttpClient client = new OkHttpClient.Builder().readTimeout(10, TimeUnit.SECONDS).build();
        Request req = new Request.Builder().url("http://127.0.0.1:" + server.getAddress().getPort() + "/").build();
        Call call = client.newCall(req);
        call.timeout().timeout(1, TimeUnit.SECONDS);   // what OkHttpTransport.applyCallTimeout does with RequestOptions.timeout
        long t0 = System.nanoTime();
        try (Response resp = call.execute()) {
            System.out.println("headers after ms=" + (System.nanoTime() - t0) / 1_000_000 + " code=" + resp.code());
            try (InputStream in = resp.body().byteStream()) {
                int n = 0; while (in.read() != -1) n++;
                System.out.println("OkHttp: body fully read bytes=" + n + " after ms=" + (System.nanoTime() - t0) / 1_000_000);
            } catch (Exception e) {
                System.out.println("OkHttp: body read failed after ms=" + (System.nanoTime() - t0) / 1_000_000 + " with " + e + " canceled=" + call.isCanceled() + " interruptFlag=" + Thread.currentThread().isInterrupted());
            }
        }
        server.stop(0);
        System.exit(0);
    }
}
