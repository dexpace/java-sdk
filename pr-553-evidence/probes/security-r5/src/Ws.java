import okhttp3.HttpUrl;
import java.net.*;
public class Ws {
    public static void main(String[] a) throws Exception {
        String[] in = {"wss:u:S3CR3T@h.example/p?x=1", "wss:/u:S3CR3T@h.example/p", "wss:///u:S3CR3T@h.example/p", "wss://u:S3CR3T@h.example/p",
            "ws:u:S3CR3T@h.example/p", "WSS:u:S3CR3T@h.example/p", "https:u:S3CR3T@h.example/p", "https:/u:S3CR3T@h.example/p", "wss:\\\\u:S3CR3T@h.example/p",
            "wss://evil.example\\@h.example/p", "https:\\\\u:S3CR3T@h.example/p"};
        HttpUrl base = HttpUrl.get("https://api.example/v1/items");
        for (String s : in) {
            HttpUrl h = HttpUrl.parse(s);
            HttpUrl r = base.resolve(s);
            System.out.println(s + "\n   parse=" + (h == null ? "null" : h + " user=" + h.username() + " pass=" + h.password() + " host=" + h.host())
                + "\n   resolve=" + (r == null ? "null" : r + " user=" + r.username() + " pass=" + r.password() + " host=" + r.host()));
            try { URI u = new URI(s); System.out.println("   URI userinfo=" + u.getRawUserInfo() + " host=" + u.getHost() + " opaque=" + u.isOpaque()); } catch (Exception e) { System.out.println("   URI " + e.getClass().getSimpleName()); }
        }
    }
}
