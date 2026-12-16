import java.lang.management.ManagementFactory;
import java.net.Proxy;
import okhttp3.*;

// What SD-31's last network interceptor costs an OkHttp call that carries no Proxy-Authorization: per-call bytes the
// calling thread allocates (OkHttp's execute() runs the whole interceptor chain there), over N calls to a local
// MockWebServer on one pooled connection, with no interceptor, with the interceptor reading the header first, and with
// it rebuilding the request whenever the route is not a plain HTTP proxy.
public class IcCost {
    static final Interceptor PRESENCE_FIRST = chain -> {
        Request r = chain.request();
        if (r.header("Proxy-Authorization") == null) return chain.proceed(r);
        Route route = chain.connection().route();
        boolean plainProxy = route.proxy().type() == Proxy.Type.HTTP && !route.requiresTunnel();
        return chain.proceed(plainProxy ? r : r.newBuilder().removeHeader("Proxy-Authorization").build());
    };
    static final Interceptor ROUTE_FIRST = chain -> {
        Request r = chain.request();
        Route route = chain.connection().route();
        boolean plainProxy = route.proxy().type() == Proxy.Type.HTTP && !route.requiresTunnel();
        return chain.proceed(plainProxy ? r : r.newBuilder().removeHeader("Proxy-Authorization").build());
    };
    public static void main(String[] a) throws Exception {
        com.sun.management.ThreadMXBean tmx = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        int n = Integer.parseInt(a[0]);
        java.net.ServerSocket ss = new java.net.ServerSocket(0, 50, java.net.InetAddress.getLoopbackAddress());
        Thread srv = new Thread(() -> {
            try {
                while (true) {
                    java.net.Socket so = ss.accept();
                    so.setTcpNoDelay(true);
                    Thread h = new Thread(() -> {
                        try {
                            java.io.InputStream in = new java.io.BufferedInputStream(so.getInputStream());
                            java.io.OutputStream out = so.getOutputStream();
                            byte[] resp = "HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\nok".getBytes("US-ASCII");
                            int state = 0;
                            while (true) {
                                int b = in.read();
                                if (b < 0) return;
                                state = (b == '\r' && (state == 0 || state == 2)) ? state + 1 : (b == '\n' && (state == 1 || state == 3)) ? state + 1 : 0;
                                if (state == 4) { out.write(resp); out.flush(); state = 0; }
                            }
                        } catch (Exception e) { }
                    });
                    h.setDaemon(true); h.start();
                }
            } catch (Exception e) { }
        });
        srv.setDaemon(true); srv.start();
        {
            HttpUrl url = HttpUrl.get("http://127.0.0.1:" + ss.getLocalPort() + "/x");
            Request req = new Request.Builder().url(url).header("Accept", "text/plain").build();
            String[] names = {"none", "presenceFirst", "routeFirst"};
            OkHttpClient base = new OkHttpClient.Builder().retryOnConnectionFailure(false).build();
            OkHttpClient[] clients = {
                base,
                base.newBuilder().addNetworkInterceptor(PRESENCE_FIRST).build(),
                base.newBuilder().addNetworkInterceptor(ROUTE_FIRST).build(),
            };
            for (int round = 0; round < 2; round++) {
                for (int c = 0; c < clients.length; c++) {
                    for (int i = 0; i < 5000; i++) try (Response r = clients[c].newCall(req).execute()) { r.body().string(); }
                    long t = Thread.currentThread().getId();
                    long before = tmx.getThreadAllocatedBytes(t);
                    for (int i = 0; i < n; i++) try (Response r = clients[c].newCall(req).execute()) { r.body().string(); }
                    long after = tmx.getThreadAllocatedBytes(t);
                    if (round == 1) System.out.printf("%-14s %8.0f B/call on the calling thread%n", names[c], (after - before) / (double) n);
                }
            }
        }
    }
}
