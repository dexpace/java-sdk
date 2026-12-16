import org.dexpace.sdk.core.http.request.Request;
import org.dexpace.sdk.core.client.HttpClient;
import org.dexpace.sdk.transport.okhttp.OkHttpTransport;
import org.dexpace.sdk.transport.jdkhttp.JdkHttpTransport;

public class MsgLeak {
    public static void main(String[] args) throws Exception {
        System.out.println("java " + System.getProperty("java.version"));
        String[] urls = { "https://localhost:1/search?q=a b&api_key=planted", "https://ıbm.example/x?api_key=planted", "https://a@b@localhost:1/x?api_key=planted", "https://exa mple.com:1/x?api_key=planted", "https://u:p@localhost:99999/x?api_key=planted" };
        for (String u : urls) {
            Request r = Request.builder().url(u).get().build();
            HttpClient t = args.length > 0 && args[0].equals("okhttp") ? OkHttpTransport.builder().build() : JdkHttpTransport.builder().build();
            try { t.execute(r).close(); System.out.println("sent?"); }
            catch (Throwable e) {
                StringBuilder sb = new StringBuilder();
                for (Throwable c = e; c != null; c = c.getCause()) sb.append(" <- ").append(c.getClass().getSimpleName()).append(": ").append(c.getMessage());
                System.out.println((args.length > 0 ? args[0] : "jdk") + ", " + u.replace("ı", "U+0131") + "\n   " + sb.toString().replace("ı", "U+0131"));
            }
        }
        System.exit(0);
    }
}
