import reactor.core.publisher.Mono;
import reactor.core.Disposable;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

public class RxRace {
  static final class Res { final AtomicInteger closed = new AtomicInteger(); void close() { closed.incrementAndGet(); } }
  public static void main(String[] a) throws Exception {
    boolean discard = a.length > 0;
    int runs = 20000, delivered = 0, closed = 0, leaked = 0, other = 0;
    for (int i = 0; i < runs; i++) {
      CompletableFuture<Res> f = new CompletableFuture<>();
      Res res = new Res();
      AtomicReference<Res> got = new AtomicReference<>();
      Mono<Res> m = Mono.fromFuture(f);
      if (discard) m = m.doOnDiscard(Res.class, Res::close);
      Disposable d = m.subscribe(got::set);
      CyclicBarrier b = new CyclicBarrier(2);
      Thread t = new Thread(() -> { try { b.await(); } catch (Exception e) {} f.complete(res); });
      t.start(); b.await(); d.dispose(); t.join();
      Thread.sleep(0);
      boolean engineCloses = !(f.isDone() && !f.isCancelled() && f.getNow(null) == res);
      if (engineCloses) res.close();
      if (got.get() != null && res.closed.get() == 0) delivered++;
      else if (got.get() == null && res.closed.get() == 1) closed++;
      else if (got.get() == null && res.closed.get() == 0) leaked++;
      else other++;
    }
    System.out.println("discardHook=" + discard + " runs=" + runs + " delivered=" + delivered + " closedOnce=" + closed + " leaked=" + leaked + " other=" + other);
  }
}
