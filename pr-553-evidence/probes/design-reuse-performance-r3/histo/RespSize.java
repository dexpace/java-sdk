import java.lang.management.ManagementFactory;
import javax.management.ObjectName;
public class RespSize {
    public static void main(String[] a) throws Exception {
        Object out = ManagementFactory.getPlatformMBeanServer().invoke(
            new ObjectName("com.sun.management:type=DiagnosticCommand"), "gcClassHistogram",
            new Object[] { new String[] { "-all" } }, new String[] { String[].class.getName() });
        org.dexpace.sdk.core.http.request.Request r = org.dexpace.sdk.core.http.request.Request.get("https://example.com/x");
        java.util.List<Object> keep = new java.util.ArrayList<>();
        for (int i = 0; i < 1000; i++) keep.add(org.dexpace.sdk.core.http.response.Response.builder().request(r)
            .protocol(org.dexpace.sdk.core.http.common.Protocol.HTTP_1_1).status(org.dexpace.sdk.core.http.response.Status.OK).build());
        out = ManagementFactory.getPlatformMBeanServer().invoke(
            new ObjectName("com.sun.management:type=DiagnosticCommand"), "gcClassHistogram",
            new Object[] { new String[] { "-all" } }, new String[] { String[].class.getName() });
        for (String line : out.toString().split("\n")) if (line.trim().endsWith("org.dexpace.sdk.core.http.response.Response")) System.out.println(line);
        for (java.lang.reflect.Field f : org.dexpace.sdk.core.http.response.Response.class.getDeclaredFields())
            if (!java.lang.reflect.Modifier.isStatic(f.getModifiers())) System.out.println("  field " + f.getType().getSimpleName() + " " + f.getName());
    }
}
