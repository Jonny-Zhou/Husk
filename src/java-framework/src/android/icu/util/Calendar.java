package android.icu.util;

import java.util.Date;
import java.util.Locale;

/** Minimal icu Calendar over java.util.GregorianCalendar: field access, arithmetic, time conversion. */
public class Calendar implements Comparable<Calendar> {
    public String getType() { return "gregory"; }
    public static final int ERA = 0, YEAR = 1, MONTH = 2, WEEK_OF_YEAR = 3, WEEK_OF_MONTH = 4,
        DAY_OF_MONTH = 5, DATE = 5, DAY_OF_YEAR = 6, DAY_OF_WEEK = 7, DAY_OF_WEEK_IN_MONTH = 8,
        AM_PM = 9, HOUR = 10, HOUR_OF_DAY = 11, MINUTE = 12, SECOND = 13, MILLISECOND = 14,
        ZONE_OFFSET = 15, DST_OFFSET = 16, YEAR_WOY = 17, DOW_LOCAL = 18, EXTENDED_YEAR = 19,
        JULIAN_DAY = 20, MILLISECONDS_IN_DAY = 21, IS_LEAP_MONTH = 22;
    public static final int SUNDAY = 1, MONDAY = 2, TUESDAY = 3, WEDNESDAY = 4, THURSDAY = 5,
        FRIDAY = 6, SATURDAY = 7;
    public static final int JANUARY = 0, FEBRUARY = 1, MARCH = 2, APRIL = 3, MAY = 4, JUNE = 5,
        JULY = 6, AUGUST = 7, SEPTEMBER = 8, OCTOBER = 9, NOVEMBER = 10, DECEMBER = 11, UNDECIMBER = 12;
    public static final int AM = 0, PM = 1;
    public static final int FIELD_COUNT = 23;

    protected final java.util.GregorianCalendar cal;

    protected Calendar() { cal = new java.util.GregorianCalendar(); }
    protected Calendar(java.util.GregorianCalendar c) { cal = c; }

    public static Calendar getInstance() { return new GregorianCalendar(); }
    public static Calendar getInstance(ULocale locale) { return new GregorianCalendar(new java.util.GregorianCalendar(locale.toLocale())); }
    public static Calendar getInstance(TimeZone zone) {
        java.util.GregorianCalendar c = new java.util.GregorianCalendar();
        c.setTimeZone(zone.toJavaTimeZone());
        return new GregorianCalendar(c);
    }
    public static Calendar getInstance(TimeZone zone, ULocale locale) {
        java.util.GregorianCalendar c = new java.util.GregorianCalendar(locale.toLocale());
        c.setTimeZone(zone.toJavaTimeZone());
        return new GregorianCalendar(c);
    }
    public static Calendar getInstance(Locale locale) { return new GregorianCalendar(new java.util.GregorianCalendar(locale)); }

    public int get(int field) { return cal.get(field); }
    public void set(int field, int value) { cal.set(field, value); }
    public void set(int year, int month, int date) { cal.set(year, month, date); }
    public void set(int year, int month, int date, int hourOfDay, int minute) { cal.set(year, month, date, hourOfDay, minute); }
    public void set(int year, int month, int date, int hourOfDay, int minute, int second) { cal.set(year, month, date, hourOfDay, minute, second); }
    public void add(int field, int amount) { cal.add(field, amount); }
    public void roll(int field, int amount) { cal.roll(field, amount); }
    public void roll(int field, boolean up) { cal.roll(field, up); }
    public void clear() { cal.clear(); }
    public void clear(int field) { cal.clear(field); }
    public boolean isSet(int field) { return cal.isSet(field); }
    public Date getTime() { return cal.getTime(); }
    public void setTime(Date date) { cal.setTime(date); }
    public long getTimeInMillis() { return cal.getTimeInMillis(); }
    public void setTimeInMillis(long millis) { cal.setTimeInMillis(millis); }
    public TimeZone getTimeZone() { return new TimeZone(cal.getTimeZone()); }
    public void setTimeZone(TimeZone zone) { cal.setTimeZone(zone.toJavaTimeZone()); }
    public int getMinimum(int field) { return cal.getMinimum(field); }
    public int getMaximum(int field) { return cal.getMaximum(field); }
    public int getActualMinimum(int field) { return cal.getActualMinimum(field); }
    public int getActualMaximum(int field) { return cal.getActualMaximum(field); }
    public int getFirstDayOfWeek() { return cal.getFirstDayOfWeek(); }
    public void setFirstDayOfWeek(int value) { cal.setFirstDayOfWeek(value); }
    public int getMinimalDaysInFirstWeek() { return cal.getMinimalDaysInFirstWeek(); }
    public void setMinimalDaysInFirstWeek(int value) { cal.setMinimalDaysInFirstWeek(value); }
    public void setLenient(boolean lenient) { cal.setLenient(lenient); }
    public boolean isLenient() { return cal.isLenient(); }
    public boolean before(Object when) { return when instanceof Calendar && cal.before(((Calendar) when).cal); }
    public boolean after(Object when) { return when instanceof Calendar && cal.after(((Calendar) when).cal); }
    public int compareTo(Calendar other) { return cal.compareTo(other.cal); }

    @Override public boolean equals(Object o) { return o instanceof Calendar && cal.equals(((Calendar) o).cal); }
    @Override public int hashCode() { return cal.hashCode(); }
    @Override public String toString() { return cal.toString(); }
    @Override public Object clone() { return new GregorianCalendar((java.util.GregorianCalendar) cal.clone()); }
}
