import java.lang.management.ManagementFactory;
import javax.management.ObjectName;
import java.util.concurrent.atomic.AtomicReference;
public class ARSize {
    public static void main(String[] a) throws Exception {
        java.util.List<Object> keep = new java.util.ArrayList<>();
        for (int i = 0; i < 1000; i++) keep.add(new AtomicReference<Object>());
        Object out = ManagementFactory.getPlatformMBeanServer().invoke(
            new ObjectName("com.sun.management:type=DiagnosticCommand"), "gcClassHistogram",
            new Object[] { new String[] { "-all" } }, new String[] { String[].class.getName() });
        for (String line : out.toString().split("\n")) if (line.contains("java.util.concurrent.atomic.AtomicReference ")) System.out.println(line);
    }
}
