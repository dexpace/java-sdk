package cons2
import lib2.H
import lib2.H2
import lib2.HImpl
import lib2.H2Impl
public fun main(args: Array<String>) {
    val h: H = HImpl(); val h2: H2 = H2Impl()
    val a = try { h.handle("a") } catch (t: Throwable) { t.toString() }
    val b = try { h2.handle2("b") } catch (t: Throwable) { t.toString() }
    println(args[0] + " H.handle(default)=" + a + " ; H2.handle2(default)=" + b)
}
