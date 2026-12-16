import java.net.*;
public class Opaque {
    public static void main(String[] a) throws Exception {
        URL root = new URL("https:api.example/x");
        System.out.println("java " + System.getProperty("java.version") + " root host='" + root.getHost() + "' authority=" + root.getAuthority() + " okhttp=" + okhttp3.HttpUrl.get(root.toExternalForm()).host());
        URL hop = new URI("https://api.example/x").resolve("https:evil.example/p").toURL();
        System.out.println("hop host='" + hop.getHost() + "' authority=" + hop.getAuthority() + " external=" + hop.toExternalForm() + " okhttp=" + okhttp3.HttpUrl.get(hop.toExternalForm()).host());
    }
}
