package neg
import org.dexpace.sdk.core.serde.Tristate
public fun f(t: Tristate<String>): Int? { val n: Int = t.fold({ return null }, { 1 }) { it.length }; return n }
