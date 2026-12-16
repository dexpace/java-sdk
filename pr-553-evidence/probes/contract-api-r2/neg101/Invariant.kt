package neg
import java.util.function.Function
public sealed class Tri2<out T> {
    public fun <R> fold(onP: Function<T, R>): R = onP.apply(null as T)
}
