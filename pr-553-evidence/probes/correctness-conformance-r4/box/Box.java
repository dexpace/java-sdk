import java.lang.management.ManagementFactory;
public class Box {
  static int sink;
  static int work(int x) { Integer b = Integer.valueOf(x + 100000); return b.intValue() + 1; }
  public static void main(String[] a) {
    com.sun.management.ThreadMXBean mx = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
    long tid = Thread.currentThread().getId();
    for (int i = 0; i < 2_000_000; i++) sink += work(i);   // warm up / compile
    long before = mx.getThreadAllocatedBytes(tid);
    int n = 1_000_000;
    for (int i = 0; i < n; i++) sink += work(i);
    long after = mx.getThreadAllocatedBytes(tid);
    System.out.printf("bytes/op=%.2f%n", (after - before) / (double) n);
  }
}
