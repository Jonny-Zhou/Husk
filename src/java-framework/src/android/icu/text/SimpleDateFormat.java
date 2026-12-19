package android.icu.text;

import android.icu.util.ULocale;

import java.util.Locale;

/** Minimal icu SimpleDateFormat over java.text.SimpleDateFormat (patterns are compatible for common use). */
public class SimpleDateFormat extends DateFormat {
    public SimpleDateFormat() { super(); }
    public SimpleDateFormat(String pattern) { super(new java.text.SimpleDateFormat(pattern)); }
    public SimpleDateFormat(String pattern, ULocale locale) { super(new java.text.SimpleDateFormat(pattern, locale.toLocale())); }
    public SimpleDateFormat(String pattern, Locale locale) { super(new java.text.SimpleDateFormat(pattern, locale)); }

    public void applyPattern(String pattern) { fmt.applyPattern(pattern); }
    public void applyLocalizedPattern(String pattern) { fmt.applyLocalizedPattern(pattern); }
    public String toPattern() { return fmt.toPattern(); }
    public String toLocalizedPattern() { return fmt.toLocalizedPattern(); }
    public void set2DigitYearStart(java.util.Date startDate) { fmt.set2DigitYearStart(startDate); }
    public java.util.Date get2DigitYearStart() { return fmt.get2DigitYearStart(); }
}
