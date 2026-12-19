package android.os;
/** Profiling trigger descriptor (apps register them through ProfilingManager; inert here). */
public final class ProfilingTrigger {
    private final int triggerType;
    private ProfilingTrigger(int triggerType) { this.triggerType = triggerType; }
    public int getTriggerType() { return triggerType; }
    public static final class Builder {
        private final int triggerType;
        public Builder(int triggerType) { this.triggerType = triggerType; }
        public Builder setRateLimitingPeriodHours(int hours) { return this; }
        public ProfilingTrigger build() { return new ProfilingTrigger(triggerType); }
    }
}
