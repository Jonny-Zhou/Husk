package android.icu.text;

import android.icu.util.Calendar;
import android.icu.util.TimeZone;
import android.icu.util.ULocale;

import java.text.ParseException;
import java.text.ParsePosition;
import java.util.Date;
import java.util.Locale;

/** Minimal icu DateFormat delegating to java.text.SimpleDateFormat. */
public class DateFormat extends Format {
    public enum HourCycle { HOUR_CYCLE_11, HOUR_CYCLE_12, HOUR_CYCLE_23, HOUR_CYCLE_24 }
    public void setContext(DisplayContext context) {}
    public DisplayContext getContext(int type) { return DisplayContext.CAPITALIZATION_NONE; }
    public static DateFormat getDateTimeInstance(int dateStyle, int timeStyle, java.util.Locale locale) { return getDateTimeInstance(dateStyle, timeStyle, ULocale.forLocale(locale)); }
    public static DateFormat getTimeInstance(int style, java.util.Locale locale) { return getTimeInstance(style, ULocale.forLocale(locale)); }
    public static DateFormat getInstanceForSkeleton(String skeleton, java.util.Locale locale) { return getInstanceForSkeleton(skeleton, ULocale.forLocale(locale)); }
    public static DateFormat getInstanceForSkeleton(String skeleton, ULocale locale) { return new SimpleDateFormat(DateTimePatternGenerator.getInstance(locale).getBestPattern(skeleton), locale); }
    public static final int FULL = 0, LONG = 1, MEDIUM = 2, SHORT = 3, DEFAULT = 2;
    public static final int DATE_FIELD = 0, YEAR_FIELD = 1, MONTH_FIELD = 2, DATE_OF_MONTH_FIELD = 3,
        HOUR_OF_DAY1_FIELD = 4, HOUR_OF_DAY0_FIELD = 5, MINUTE_FIELD = 6, SECOND_FIELD = 7,
        MILLISECOND_FIELD = 8, DAY_OF_WEEK_FIELD = 9, DAY_OF_YEAR_FIELD = 10, DAY_OF_WEEK_IN_MONTH_FIELD = 11,
        WEEK_OF_YEAR_FIELD = 12, WEEK_OF_MONTH_FIELD = 13, AM_PM_FIELD = 14, HOUR1_FIELD = 15,
        HOUR0_FIELD = 16, TIMEZONE_FIELD = 17;

    protected java.text.SimpleDateFormat fmt;

    protected DateFormat() { fmt = new java.text.SimpleDateFormat(); }
    protected DateFormat(java.text.SimpleDateFormat f) { fmt = f; }

    @Override public StringBuffer format(Object obj, StringBuffer toAppendTo, java.text.FieldPosition pos) {
        return fmt.format(obj, toAppendTo, pos);
    }
    @Override public Object parseObject(String source, ParsePosition pos) { return fmt.parse(source, pos); }

    public String format(Date date) { return fmt.format(date); }
    public String format(long date) { return fmt.format(new Date(date)); }
    public String format(Calendar cal) { return fmt.format(cal.getTime()); }
    public StringBuffer format(Date date, StringBuffer toAppendTo, java.text.FieldPosition pos) {
        return fmt.format(date, toAppendTo, pos);
    }
    public Date parse(String text) throws ParseException { return fmt.parse(text); }
    public Date parse(String text, ParsePosition pos) { return fmt.parse(text, pos); }
    public void setCalendar(Calendar cal) { fmt.setCalendar(java.util.Calendar.getInstance(cal.getTimeZone().toJavaTimeZone())); }
    public void setTimeZone(TimeZone zone) { fmt.setTimeZone(zone.toJavaTimeZone()); }
    public TimeZone getTimeZone() { return new TimeZone(fmt.getTimeZone()); }
    public void setLenient(boolean lenient) { fmt.setLenient(lenient); }
    public boolean isLenient() { return fmt.isLenient(); }

    public static DateFormat getInstance() { return new SimpleDateFormat(); }
    public static DateFormat getDateInstance() { return new SimpleDateFormat("yyyy-MM-dd"); }
    public static DateFormat getDateInstance(int style) { return new SimpleDateFormat(patternFor(style, false)); }
    public static DateFormat getDateInstance(int style, ULocale locale) { return new SimpleDateFormat(patternFor(style, false), locale); }
    public static DateFormat getDateInstance(int style, Locale locale) { return new SimpleDateFormat(patternFor(style, false), locale); }
    public static DateFormat getTimeInstance() { return new SimpleDateFormat("HH:mm:ss"); }
    public static DateFormat getTimeInstance(int style) { return new SimpleDateFormat(patternFor(style, true)); }
    public static DateFormat getTimeInstance(int style, ULocale locale) { return new SimpleDateFormat(patternFor(style, true), locale); }
    public static DateFormat getDateTimeInstance() { return new SimpleDateFormat("yyyy-MM-dd HH:mm:ss"); }
    public static DateFormat getDateTimeInstance(int dateStyle, int timeStyle) {
        return new SimpleDateFormat(patternFor(dateStyle, false) + " " + patternFor(timeStyle, true));
    }
    public static DateFormat getDateTimeInstance(int dateStyle, int timeStyle, ULocale locale) {
        return new SimpleDateFormat(patternFor(dateStyle, false) + " " + patternFor(timeStyle, true), locale);
    }
    public static DateFormat getPatternInstance(String skeleton) { return new SimpleDateFormat(skeleton); }
    public static DateFormat getPatternInstance(String skeleton, ULocale locale) { return new SimpleDateFormat(skeleton, locale); }

    private static String patternFor(int style, boolean time) {
        if (time) return style == SHORT ? "HH:mm" : "HH:mm:ss";
        switch (style) {
            case FULL: case LONG: return "yyyy年M月d日";
            case SHORT: return "yy/M/d";
            default: return "yyyy-MM-dd";
        }
    }
}
