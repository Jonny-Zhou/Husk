package android.system;

public final class StructTimespec {
    public final long tv_sec;
    public final long tv_nsec;

    public StructTimespec(long sec, long nsec) { tv_sec = sec; tv_nsec = nsec; }

    @Override public String toString() { return "StructTimespec[tv_sec=" + tv_sec + ",tv_nsec=" + tv_nsec + "]"; }
}
