import java.lang.ref.WeakReference;
public class G { public static void main(String[] a) throws Exception {
  WeakReference<Object> r = new WeakReference<>(new Object());
  System.gc(); Thread.sleep(200);
  System.out.println("cleared=" + (r.get() == null));
}}
