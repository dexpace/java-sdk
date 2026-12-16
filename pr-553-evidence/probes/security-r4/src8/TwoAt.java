import java.net.*;
public class TwoAt {
    public static void main(String[] a) throws Exception {
        System.out.print("java " + System.getProperty("java.version") + ": ");
        for (String s : new String[] {"https://a@b@api.example/p", "https://bob@corp.example:S3CR3T@api.example/p", "https://api.example@@evil.example/p", "http://u@v:S@h:8080/p"}) {
            URL u = new URL(s);
            System.out.print("[" + s + " host='" + u.getHost() + "' userInfo=" + u.getUserInfo() + " authority=" + u.getAuthority() + " port=" + u.getPort() + "] ");
        }
        System.out.println();
    }
}
