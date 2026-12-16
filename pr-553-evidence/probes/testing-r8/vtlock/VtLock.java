import java.net.*; import java.nio.*; import java.nio.channels.*; import java.util.concurrent.*; import java.util.concurrent.locks.*;
/** One carrier: does a virtual thread interrupting another blocked in a SocketChannel read unmount while it holds a lock,
 *  so that a third spinning on tryLock() without yielding holds the carrier from it? Usage: VtLock <hot|yield> <runs> */
public class VtLock {
  public static void main(String[] a) throws Exception {
    boolean yield = a[0].equals("yield"); int runs = Integer.parseInt(a[1]);
    ServerSocketChannel server = ServerSocketChannel.open(); server.bind(new InetSocketAddress("127.0.0.1", 0));
    for (int r = 0; r < runs; r++) {
      SocketChannel ch = SocketChannel.open(server.getLocalAddress()); SocketChannel peer = server.accept();
      ReentrantLock table = new ReentrantLock(); CountDownLatch done = new CountDownLatch(3); CountDownLatch reading = new CountDownLatch(1);
      Thread reader = Thread.ofVirtual().start(() -> { try { reading.countDown(); ch.read(ByteBuffer.allocate(1)); } catch (Exception e) { } done.countDown(); });
      reading.await(); Thread.sleep(50);
      Thread.ofVirtual().start(() -> { table.lock(); try { Thread.ofVirtual().start(() -> { while (!table.tryLock()) { if (yield) Thread.yield(); } table.unlock(); done.countDown(); }); reader.interrupt(); } finally { table.unlock(); } done.countDown(); });
      boolean ok = done.await(5, TimeUnit.SECONDS);
      if (!ok) { System.out.println(System.getProperty("java.version") + " " + a[0] + ": run " + r + " not done after 5 s"); System.exit(0); }
      peer.close();
    }
    System.out.println(System.getProperty("java.version") + " " + a[0] + ": all " + runs + " runs done");
    System.exit(0);
  }
}
