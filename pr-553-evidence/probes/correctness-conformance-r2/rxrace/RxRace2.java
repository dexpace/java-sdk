import reactor.core.publisher.Mono;
import reactor.core.CoreSubscriber;
import org.reactivestreams.Subscription;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

public class RxRace2 {
  static final class Res { final AtomicInteger closed = new AtomicInteger(); void close() { closed.incrementAndGet(); } }
  static final class Rec implements CoreSubscriber<Res> {
    final AtomicReference<Res> got = new AtomicReference<>(); volatile Subscription s;
    public void onSubscribe(Subscription s) { this.s = s; s.request(1); }
    public void onNext(Res r) { got.set(r); }   // records even after cancel: RS allows onNext after cancel
    public void onError(Throwable t) {} public void onComplete() {}
  }
  public static void main(String[] a) throws Exception {
    boolean discard = a.length > 0;
    int runs = 20000, delivered = 0, closed = 0, leaked = 0, other = 0;
    for (int i = 0; i < runs; i++) {
      CompletableFuture<Res> f = new CompletableFuture<>();
      Res res = new Res();
      Mono<Res> m = Mono.fromFuture(f);
      if (discard) m = m.doOnDiscard(Res.class, Res::close);
      Rec rec = new Rec();
      m.subscribe(rec);
      CyclicBarrier b = new CyclicBarrier(2);
      Thread t = new Thread(() -> { try { b.await(); } catch (Exception e) {} f.complete(res); });
      t.start(); b.await(); rec.s.cancel(); t.join();
      boolean engineCloses = !(f.isDone() && !f.isCancelled() && f.getNow(null) == res);
      if (engineCloses) res.close();
      if (rec.got.get() != null && res.closed.get() == 0) delivered++;
      else if (rec.got.get() == null && res.closed.get() == 1) closed++;
      else if (rec.got.get() == null && res.closed.get() == 0) leaked++;
      else other++;
    }
    System.out.println("discardHook=" + discard + " runs=" + runs + " onNext=" + delivered + " closedOnce=" + closed + " dropped=" + leaked + " other=" + other);
  }
}
