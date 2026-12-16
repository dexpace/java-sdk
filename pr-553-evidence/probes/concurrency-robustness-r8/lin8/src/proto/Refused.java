package proto;
/** A call bound to a parent its call deadline already aborted: the refused registration's kind. -Dplant.REFUSE_AS_CANCELLED */
public final class Refused {
    public static void main(String[] a) {
        CallState o = new CallState(Runnable::run), s = new CallState(Runnable::run);
        o.cancel(CallState.DEADLINE);
        boolean registered = o.registerBound(s);
        if (Boolean.getBoolean("plant.REFUSE_AS_CANCELLED") && !registered) { s = new CallState(Runnable::run); s.cancel(CallState.CANCELLED); }
        System.out.println("registered=" + registered + " bound call's abort bits=" + s.abortBits() + (s.abortBits() == CallState.DEADLINE ? " (deadline: CALL-6 holds)" : " (cancelled: CALL-6 broken)"));
    }
}
