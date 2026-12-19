package android.icu.util;
/** Buddhist calendar: Gregorian with the year offset by 543. */
public class BuddhistCalendar extends GregorianCalendar {
    public BuddhistCalendar() { super(); }
    public BuddhistCalendar(java.util.Locale locale) { super(locale); }
    @Override public String getType() { return "buddhist"; }
}
