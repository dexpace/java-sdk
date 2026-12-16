package probe.pagination

import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.pagination.CloseablePages
import org.dexpace.sdk.core.pagination.Page
import org.dexpace.sdk.core.pagination.PaginationStrategy
import probe.client.Sender
import probe.http.request.RequestOptions
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executor
import java.util.function.Consumer
import java.util.stream.Stream

public class Paginator<T> @JvmOverloads constructor(
    private val sender: Sender,
    private val initialRequest: Request,
    private val strategy: PaginationStrategy<T>,
    private val maxPages: Long = Long.MAX_VALUE,
    private val options: RequestOptions = RequestOptions.EMPTY,
) {
    public fun iterateAll(): Iterable<T> = TODO()
    public fun streamAll(): Stream<T> = TODO()
    public fun byPage(): CloseablePages<T> = TODO()
}

public class AsyncPaginator<T> @JvmOverloads constructor(
    private val sender: Sender,
    private val initialRequest: Request,
    private val strategy: PaginationStrategy<T>,
    private val maxPages: Long = Long.MAX_VALUE,
    private val options: RequestOptions = RequestOptions.EMPTY,
    private val executor: Executor? = null,
) {
    public fun forEachAsync(consumer: Consumer<in T>): CompletableFuture<Void> = TODO()
    public fun collectAllAsync(): CompletableFuture<List<T>> = TODO()
    public fun forEachPageAsync(consumer: Consumer<in Page<T>>): CompletableFuture<Void> = TODO()
}
