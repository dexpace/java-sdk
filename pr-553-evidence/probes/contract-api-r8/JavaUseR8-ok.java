package jprobe;

import java.io.IOException;
import java.io.InterruptedIOException;
import org.dexpace.sdk.core.client.Call;
import org.dexpace.sdk.core.client.HttpTransport;
import org.dexpace.sdk.core.client.TransportFailures;
import org.dexpace.sdk.core.http.request.Request;
import org.dexpace.sdk.core.http.response.Response;


/** A third-party Java 8 transport over a native call declaring only IOException (OkHttp's shape). */
public final class JavaUseR8 implements HttpTransport {
    private final NativeCall nativeCall;
    public JavaUseR8(NativeCall nativeCall) { this.nativeCall = nativeCall; }

    @Override
    public Response execute(Request request, Call call) throws IOException {
        TransportFailures.checkBeforeSend(call);
        try {
            return nativeCall.execute();
        } catch (IOException e) {
            throw TransportFailures.classify(e, call);
        } catch (Exception e) {
            // javac refuses catch (InterruptedException e) here: the native member declares only IOException.
            if (e instanceof InterruptedException) {
                throw TransportFailures.interrupted((InterruptedException) e, call);
            }
            throw (RuntimeException) e;
        }
    }

    /** The JDK shape: a wait that declares InterruptedException, caught by name. */
    static Response jdkShape(java.util.concurrent.CompletableFuture<Response> f, Call call) throws IOException {
        try {
            return f.get();
        } catch (InterruptedException e) {
            InterruptedIOException x = TransportFailures.interrupted(e, call);
            throw x;
        } catch (java.util.concurrent.ExecutionException e) {
            throw new IOException(e.getCause());
        }
    }
}

/** OkHttp's Call.execute shape as Java sees it: declares IOException alone. */
interface NativeCall { Response execute() throws IOException; }
