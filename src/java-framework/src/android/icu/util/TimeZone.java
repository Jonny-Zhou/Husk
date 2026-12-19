package android.icu.util;

/** Minimal icu TimeZone over java.util.TimeZone. */
public class TimeZone {
    private final java.util.TimeZone zone;

    protected TimeZone(java.util.TimeZone z) { zone = z; }

    public java.util.TimeZone toJavaTimeZone() { return zone; }
    public String getID() { return zone.getID(); }
    public int getOffset(long date) { return zone.getOffset(date); }
    public int getRawOffset() { return zone.getRawOffset(); }
    public boolean useDaylightTime() { return zone.useDaylightTime(); }
    public boolean inDaylightTime(java.util.Date date) { return zone.inDaylightTime(date); }
    public String getDisplayName() { return zone.getDisplayName(); }
    public String getDisplayName(ULocale locale) { return zone.getDisplayName(locale.toLocale()); }
    public String getDisplayName(boolean daylight, int style, ULocale locale) {
        return zone.getDisplayName(daylight, style, locale.toLocale());
    }

    public static final int SHORT = 0, LONG = 1;

    public static TimeZone getDefault() { return new TimeZone(java.util.TimeZone.getDefault()); }
    public static TimeZone getTimeZone(String id) { return new TimeZone(java.util.TimeZone.getTimeZone(id)); }
    public static TimeZone getTimeZone(ULocale locale) { return getDefault(); }
    public static String[] getAvailableIDs() { return java.util.TimeZone.getAvailableIDs(); }

    @Override public boolean equals(Object o) { return o instanceof TimeZone && zone.equals(((TimeZone) o).zone); }
    @Override public int hashCode() { return zone.hashCode(); }
    @Override public String toString() { return zone.toString(); }
}
