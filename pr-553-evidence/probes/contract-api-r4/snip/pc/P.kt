package pc
public class P private constructor(public val a: String, public val n: Int) {
    public companion object { @JvmStatic public fun of(a: String, n: Int): P = P(a, n) }
}
