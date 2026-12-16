package neg.b
public class Order private constructor() {
    public companion object {
        @JvmField public val NONE: Order = Order()
        @JvmStatic public fun before(vararg pluginIds: String): Order = Order()
        @JvmStatic public fun after(vararg pluginIds: String): Order = Order()
    }
    public fun before(vararg pluginIds: String): Order = this
    public fun after(vararg pluginIds: String): Order = this
}
