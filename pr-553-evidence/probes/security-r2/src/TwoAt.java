import java.net.*;
public class TwoAt {
    public static void main(String[] a) throws Exception {
        String s = "https://bob@corp.example:S3CR3T@api.example/p";
        URI u = new URI("https://api.example/start").resolve(s);
        System.out.println("java " + System.getProperty("java.version") + " URI.userInfo=" + u.getUserInfo() + " URI.host=" + u.getHost() + " URI.authority=" + u.getRawAuthority());
        URL url = u.toURL();
        System.out.println("URL.userInfo=" + url.getUserInfo() + " URL.host='" + url.getHost() + "' URL.authority=" + url.getAuthority() + " okhttp host=" + okhttp3.HttpUrl.get(url.toExternalForm()).host() + " okhttp password=" + okhttp3.HttpUrl.get(url.toExternalForm()).password());
    }
}
