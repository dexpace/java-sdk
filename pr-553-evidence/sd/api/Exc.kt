package probe.http.response.exception

import org.dexpace.sdk.core.http.response.exception.Retryable
import java.io.IOException

/** The call deadline passed. Terminal: never retried. Not an InterruptedIOException. */
public class DeadlineExceededException(message: String, cause: Throwable? = null) : IOException(message, cause), Retryable {
    override val isRetryable: Boolean get() = false
}
