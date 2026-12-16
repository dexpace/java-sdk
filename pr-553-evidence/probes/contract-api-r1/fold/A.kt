package fa
import java.util.function.Function
import java.util.function.Supplier
public sealed class Tri<out T> {
    public object Absent : Tri<Nothing>()
    public data class Present<T>(val v: T) : Tri<T>()
    public inline fun <R> fold(onAbsent: Supplier<R>, onPresent: Function<in T, R>): R = when (this) { is Absent -> onAbsent.get(); is Present -> onPresent.apply(v) }
}
