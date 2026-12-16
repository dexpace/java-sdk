package probe3
class Order private constructor(private val b: Set<String>, private val a: Set<String>) {
    companion object {
        @JvmField val NONE: Order = Order(emptySet(), emptySet())
        @JvmStatic fun before(vararg pluginIds: String): Order = NONE.before(*pluginIds)
        @JvmStatic fun after(vararg pluginIds: String): Order = NONE.after(*pluginIds)
    }
    fun before(vararg pluginIds: String): Order = Order(b + pluginIds, a)
    fun after(vararg pluginIds: String): Order = Order(b, a + pluginIds)
}
