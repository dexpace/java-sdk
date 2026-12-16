package p;

import org.dexpace.sdk.core.instrumentation.TraceId;

final class UseNoop {
    static Object noop() { return TraceId.getNOOP(); }
}
