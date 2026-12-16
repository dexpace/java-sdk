import okhttp3.*;
import java.util.concurrent.*;
public final class OkInterruptProbe {
    public static void main(String[] a) throws Exception {
        com.sun.net.httpserver.HttpServer server = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", ex -> { try { Thread.sleep(3000); ex.sendResponseHeaders(200, -1); ex.close(); } catch (Exception e) { } });
        server.setExecutor(Executors.newCachedThreadPool());
        server.start();
        OkHttpClient client = new OkHttpClient.Builder().readTimeout(java.time.Duration.ofSeconds(10)).build();
        Call call = client.newCall(new Request.Builder().url("http://127.0.0.1:" + server.getAddress().getPort() + "/").build());
        Thread caller = Thread.currentThread();
        Executors.newSingleThreadScheduledExecutor().schedule(caller::interrupt, 300, TimeUnit.MILLISECONDS);
        long t0 = System.nanoTime();
        try { Response r = call.execute(); System.out.println("returned after ms=" + (System.nanoTime()-t0)/1_000_000 + " code=" + r.code() + " flag=" + Thread.currentThread().isInterrupted()); r.close(); }
        catch (Exception e) { System.out.println("execute threw after ms=" + (System.nanoTime()-t0)/1_000_000 + ": " + e + " flag=" + Thread.currentThread().isInterrupted()); }
        System.exit(0);
    }
}
