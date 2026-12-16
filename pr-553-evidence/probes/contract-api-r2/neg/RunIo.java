import org.dexpace.sdk.core.client.Call;
final class RunIo {
    static void f(Call call, java.io.OutputStream out) throws java.io.IOException {
        call.getContext().run(() -> out.write(1));
    }
}
