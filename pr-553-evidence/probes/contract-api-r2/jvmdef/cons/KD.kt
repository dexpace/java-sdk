package cons
import lib.I
import lib.J
import lib.Base
public class KD : I { override fun a(): String = "kd-a" }
public interface MyI : I { public fun d(): String = "d-default" }
public class KS : MyI { override fun a(): String = "ks-a" }
public class KB : Base() { override fun a(): String = "kb-a" }
public class KJ : J { override fun a(): String = "kj-a" }
public fun run(tag: String) {
    val r = mutableListOf<String>()
    for ((n, f) in listOf<Pair<String, () -> String>>(
        "KD.b via class" to { KD().b() },
        "KD.b via I" to { (KD() as I).b() },
        "KS.b" to { KS().b() }, "KS.d" to { KS().d() },
        "KB.b" to { KB().b() }, "KB.c" to { KB().c() },
        "KJ.c" to { KJ().c() }, "KJ.b" to { KJ().b() },
    )) {
        r += try { "$n=" + f() } catch (t: Throwable) { "$n=" + t.javaClass.simpleName + ":" + t.message }
    }
    println("$tag " + r.joinToString("; "))
}
