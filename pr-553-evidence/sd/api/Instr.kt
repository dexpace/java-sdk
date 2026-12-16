package probe.instrumentation

/** Captures thread-bound context on the calling thread of sendAsync. */
public fun interface ContextPropagator {
    public fun capture(): Restorer
}

/** Installs a captured context; closing the returned scope restores what was there before. */
public fun interface Restorer {
    public fun restore(): AutoCloseable
}

/** The call's captured context, final; `run` restores it around a block on any thread. */
public class CapturedContext internal constructor(private val restorers: List<Restorer>) {
    public fun run(block: Runnable) {
        val scopes = restorers.map { it.restore() }
        try { block.run() } finally { scopes.asReversed().forEach { it.close() } }
    }
}
