package jn
import java.time.Duration
public enum class DroppedHeaderLogging { ONCE_PER_HEADER, OFF }
public class T private constructor(public val rt: Duration?, public val d: DroppedHeaderLogging, public val read: Duration) {
    public companion object {
        @JvmStatic @JvmOverloads
        public fun create(client: java.net.http.HttpClient, responseTimeout: Duration? = null,
            droppedHeaderLogging: DroppedHeaderLogging = DroppedHeaderLogging.ONCE_PER_HEADER,
            readTimeout: Duration = Duration.ofSeconds(10)): T = T(responseTimeout, droppedHeaderLogging, readTimeout).also { client.hashCode() }
    }
}
