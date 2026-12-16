import org.dexpace.sdk.core.auth.TokenRequest;
import java.util.*;
public class RunEq { public static void main(String[] a) {
  List<String> s = new ArrayList<>(Arrays.asList("read"));
  TokenRequest t = TokenRequest.of(s); s.add("write");
  System.out.println(TokenRequest.of(Arrays.asList("read")).equals(t) + " " + t.getScopes());
  try { t.getScopes().add("x"); System.out.println("mutable"); } catch (UnsupportedOperationException e) { System.out.println("unmodifiable"); }
} }
