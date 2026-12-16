import java.lang.management.ManagementFactory;
public final class AllocProbe {
    static Object sink;
    public static void main(String[] a) {
        com.sun.management.ThreadMXBean b = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        long id = Thread.currentThread().getId();
        System.out.println("supported=" + b.isThreadAllocatedMemorySupported() + " enabled=" + b.isThreadAllocatedMemoryEnabled());
        long before = b.getThreadAllocatedBytes(id);
        for (int i = 0; i < 1000; i++) sink = new byte[1024];
        long after = b.getThreadAllocatedBytes(id);
        long[] ids = { id };
        long arr = b.getThreadAllocatedBytes(ids)[0];
        System.out.println("java " + System.getProperty("java.version") + " single=" + (after - before) + " B for ~1 MB allocated; array-form now=" + arr + " single-form now=" + b.getThreadAllocatedBytes(id));
    }
}
