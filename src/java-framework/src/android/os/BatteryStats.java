package android.os;
/** Hidden battery-stats record; present so reflective probes resolve with empty stats. */
public class BatteryStats {
    public static class Timer {
        public long getTotalTimeLocked(long elapsedRealtimeUs, int which) { return 0; }
        public int getCountLocked(int which) { return 0; }
    }
    public static class Uid {
        public int getUid() { return 0; }
        public long getTcpBytesReceived(int which) { return 0; }
        public long getTcpBytesSent(int which) { return 0; }
        public long getFullWifiLockTime(long elapsedRealtimeUs, int which) { return 0; }
        public long getWifiRunningTime(long elapsedRealtimeUs, int which) { return 0; }
        public long getWifiScanTime(long elapsedRealtimeUs, int which) { return 0; }
        public java.util.Map<String, Proc> getProcessStats() { return java.util.Collections.emptyMap(); }
        public java.util.Map<Integer, Sensor> getSensorStats() { return java.util.Collections.emptyMap(); }
        public java.util.Map<String, Wakelock> getWakelockStats() { return java.util.Collections.emptyMap(); }
        public static class Proc {
            public long getUserTime(int which) { return 0; }
            public long getSystemTime(int which) { return 0; }
            public int getStarts(int which) { return 0; }
            public long getForegroundTime(int which) { return 0; }
            public long getTimeAtCpuSpeedStep(int step, int which) { return 0; }
        }
        public static class Sensor {
            public Timer getSensorTime() { return new Timer(); }
            public int getHandle() { return 0; }
        }
        public static class Wakelock {
            public Timer getWakeTime(int which) { return new Timer(); }
        }
    }
}
