package neg
import java.util.function.Function
import java.util.function.Supplier
public sealed class Tri<out T> {
    public object A : Tri<Nothing>()
    public inline fun <R> fold(onA: Supplier<out R>, onP: Function<in T, out R>): R = if (this is A) onA.get() else onP.apply(null as T)
}
