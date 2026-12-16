package p;

import org.dexpace.sdk.core.instrumentation.InstrumentationContext;
import org.dexpace.sdk.core.instrumentation.Span;
import org.dexpace.sdk.core.instrumentation.TraceIdType;

public final class JavaCtx implements InstrumentationContext {
    @Override public TraceIdType getTraceIdType() { return null; }
    public String getTraceId() { return "00000000000000000000000000000000"; }
    public String getSpanId() { return "0000000000000000"; }
    public String getTraceFlags() { return "00"; }
    public String getTraceState() { return ""; }
    @Override public boolean isValid() { return false; }
    @Override public boolean isRemote() { return false; }
    @Override public Span getSpan() { return null; }
}
