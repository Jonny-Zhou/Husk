package android.icu.util;
/** Gregorian calendar over the core's Calendar (benchmark apps ask Calendar.getInstance and cast). */
public class GregorianCalendar extends Calendar {
    public GregorianCalendar() { super(); }
    GregorianCalendar(java.util.GregorianCalendar c) { super(c); }
    public GregorianCalendar(java.util.Locale locale) { super(); }
    public GregorianCalendar(ULocale locale) { super(); }
    public GregorianCalendar(java.util.TimeZone zone) { super(); }
    @Override public String getType() { return "gregory"; }
    public boolean isLeapYear(int year) { return (year % 4 == 0 && year % 100 != 0) || year % 400 == 0; }
}
