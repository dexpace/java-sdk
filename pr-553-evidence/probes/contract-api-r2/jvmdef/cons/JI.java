package cons;
public class JI implements lib.I {
    public String a() { return "ji-a"; }
    public static void main(String[] args) {
        String tag = args[0];
        System.out.println(tag + " JI.b=" + new JI().b() + "; Impl.b(invokevirtual)=" + new lib.Impl().b());
        cons.KDKt.run(tag);
    }
}
