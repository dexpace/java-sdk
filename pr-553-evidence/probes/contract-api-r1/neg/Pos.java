import org.dexpace.sdk.core.client.*;
import org.dexpace.sdk.core.auth.*;
import org.dexpace.sdk.core.http.pipeline.*;
import java.io.IOException;
class Pos {
    void close(HttpClient t) { t.close(); }
    TokenCredential cred() { return (tr, s) -> { throw new IOException("x"); }; }
    TimedWait w(java.util.concurrent.CountDownLatch l) { return rem -> l.await(rem.toNanos(), java.util.concurrent.TimeUnit.NANOSECONDS); }
    FailureHook fh() { return (e, c) -> { throw new IOException("replace"); }; }
}
