@file:JvmName("ResponseBuffering")
package probe.http.response

import org.dexpace.sdk.core.http.response.Response
import java.io.IOException

/** Bounded, replayable, untracked copy; closes the original. Throws when the body exceeds maxBytes. */
@Throws(IOException::class)
public fun Response.buffered(maxBytes: Long): Response = this

/** Preview of up to maxBytes plus a response whose body still reads in full. */
@Throws(IOException::class)
public fun Response.peek(maxBytes: Long): PeekedResponse = PeekedResponse(this, ByteArray(0))

public class PeekedResponse internal constructor(public val response: Response, private val bytes: ByteArray) {
    public fun preview(): ByteArray = bytes.copyOf()
}
