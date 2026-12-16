package lib
public interface I { public fun a(): String; public fun b(): String = "b-default" }
public interface J : I { public fun c(): String = "c-default" }
public class Impl : I { override fun a(): String = "impl-a" }
public abstract class Base : J
