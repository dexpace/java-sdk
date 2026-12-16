package probe.events

import java.time.Duration

public class EventDefinition<T : Any> private constructor(public val name: String, public val payloadType: Class<T>) {
    override fun toString(): String = "EventDefinition($name)"
    public companion object {
        @JvmStatic
        public fun <T : Any> of(name: String, payloadType: Class<T>): EventDefinition<T> = EventDefinition(name, payloadType)
    }
}

/** Plugin-facing receiver of raised events. */
public interface EventSink {
    public fun observes(definition: EventDefinition<*>): Boolean
    public fun <T : Any> accept(definition: EventDefinition<T>, payload: T, callId: Long)
}

public class RetryScheduled internal constructor(
    public val callId: Long,
    public val reason: String,
    public val delay: Duration,
    public val retryAfterUsed: Boolean,
    public val nextAttempt: Int,
)

public object CoreEvents {
    @JvmField
    public val RETRY_SCHEDULED: EventDefinition<RetryScheduled> = EventDefinition.of("dexpace.retry.scheduled", RetryScheduled::class.java)
}
