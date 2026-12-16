package fb
import java.util.function.Function
import java.util.function.Supplier
public sealed class Tri<out T> {
    public object Absent : Tri<Nothing>()
    public class Present<T>(public val v: T) : Tri<T>()
    public fun <R> fold(onAbsent: Supplier<R>, onPresent: Function<in T, R>): R = when (this) { is Absent -> onAbsent.get(); is Present -> onPresent.apply(v) }
}
internal fun caller(t: Tri<String>): Int? { val n = t.fold({ return null }) { it.length }; return n }
internal fun caller2(t: Tri<String>): Int = t.fold({ 0 }) { it.length }
