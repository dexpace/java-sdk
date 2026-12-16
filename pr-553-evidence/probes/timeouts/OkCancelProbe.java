import okhttp3.*;
import java.util.concurrent.*;
public final class OkCancelProbe {
    public static void main(String[] a) throws Exception {
        com.sun.net.httpserver.HttpServer server = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", ex -> { try { Thread.sleep(3000); ex.sendResponseHeaders(200, -1); ex.close(); } catch (Exception e) { } });
        server.setExecutor(Executors.newCachedThreadPool());
        server.start();
        OkHttpClient client = new OkHttpClient();
        Call call = client.newCall(new Request.Builder().url("http://127.0.0.1:" + server.getAddress().getPort() + "/").build());
        Executors.newSingleThreadScheduledExecutor().schedule(call::cancel, 300, TimeUnit.MILLISECONDS);
        long t0 = System.nanoTime();
        try { call.execute().close(); System.out.println("returned"); }
        catch (Exception e) { System.out.println("execute threw after ms=" + (System.nanoTime()-t0)/1_000_000 + ": " + e + " isInterruptedIOException=" + (e instanceof java.io.InterruptedIOException) + " isCanceled=" + call.isCanceled()); }
        System.exit(0);
    }
}
