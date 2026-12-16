package cons
import lib.Base
import lib.I
public class KB2 : Base() { override fun a(): String = "kb2-a"; override fun c(): String = super.c() + "!"; override fun b(): String = super.b() + "?" }
public class KD2 : I { override fun a(): String = "kd2-a"; override fun b(): String = super.b() + "?" }
public fun main(args: Array<String>) { println(args[0] + " KB2.c=" + KB2().c() + " KB2.b=" + KB2().b() + " KD2.b=" + KD2().b()) }
