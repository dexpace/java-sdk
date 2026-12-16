import org.dexpace.sdk.core.instrumentation.UrlRedactor;
public class ValRed { public static void main(String[] a) {
  for (String v : new String[]{"/a b?api_key=S3CR3T", "///h/p?api_key=S3CR3T", "////h/p?api_key=S3CR3T", "//?api_key=S3CR3T", "::not a url::", "https://B\\@A/?api_key=S3CR3T", "/a|b#k=S3CR3T", "https://u:S3CR3T@a b/"}) {
    String base; try { base = UrlRedactor.redactUrlValue(v); } catch (Throwable t) { base = "THREW " + t; }
    System.out.println(v + "  | a204323 redactUrlValue=" + base + "  | SD-70 model=" + Corpus6.modelValue(v));
  } } }
