package lib2
public interface H {
    public fun handle(x: String, strict: Boolean = false): String
}
public interface H2 {
    public fun handle2(x: String, strict: Boolean = false): String = "h2:$x:$strict"
}
public class HImpl : H { override fun handle(x: String, strict: Boolean): String = "himpl:$x:$strict" }
public class H2Impl : H2
