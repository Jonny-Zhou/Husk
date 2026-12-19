package android.icu.text;

import android.icu.util.ULocale;

import java.text.FieldPosition;
import java.text.ParseException;
import java.text.ParsePosition;
import java.util.Locale;

/** Minimal icu NumberFormat delegating to java.text.NumberFormat. */
public class NumberFormat extends Format {
    public static final int INTEGER_FIELD = 0, FRACTION_FIELD = 1, EXPONENT_FIELD = 2, EXPONENT_SIGN_FIELD = 3,
        EXPONENT_SYMBOL_FIELD = 4, GROUPING_SEPARATOR_FIELD = 5, DECIMAL_SEPARATOR_FIELD = 6,
        SIGN_FIELD = 7, PERCENT_FIELD = 8, PERMILLE_FIELD = 9, CURRENCY_FIELD = 10, FRACTION_SIGN_FIELD = 11;

    protected java.text.NumberFormat nfmt = java.text.NumberFormat.getInstance();

    protected NumberFormat() {}

    public String format(double number) { return nfmt.format(number); }
    public String format(long number) { return nfmt.format(number); }
    public String format(java.math.BigDecimal number) { return nfmt.format(number); }
    public String format(java.math.BigInteger number) { return nfmt.format(number); }
    public Number parse(String text) throws ParseException { return nfmt.parse(text); }
    public Number parse(String text, ParsePosition pos) { return nfmt.parse(text, pos); }

    @Override public StringBuffer format(Object obj, StringBuffer toAppendTo, FieldPosition pos) {
        return nfmt.format(obj, toAppendTo, pos);
    }
    @Override public Object parseObject(String source, ParsePosition pos) { return nfmt.parse(source, pos); }

    public boolean isGroupingUsed() { return nfmt.isGroupingUsed(); }
    public void setGroupingUsed(boolean newValue) { nfmt.setGroupingUsed(newValue); }
    public int getMaximumIntegerDigits() { return nfmt.getMaximumIntegerDigits(); }
    public void setMaximumIntegerDigits(int newValue) { nfmt.setMaximumIntegerDigits(newValue); }
    public int getMinimumIntegerDigits() { return nfmt.getMinimumIntegerDigits(); }
    public void setMinimumIntegerDigits(int newValue) { nfmt.setMinimumIntegerDigits(newValue); }
    public int getMaximumFractionDigits() { return nfmt.getMaximumFractionDigits(); }
    public void setMaximumFractionDigits(int newValue) { nfmt.setMaximumFractionDigits(newValue); }
    public int getMinimumFractionDigits() { return nfmt.getMinimumFractionDigits(); }
    public void setMinimumFractionDigits(int newValue) { nfmt.setMinimumFractionDigits(newValue); }
    public boolean isParseIntegerOnly() { return nfmt.isParseIntegerOnly(); }
    public void setParseIntegerOnly(boolean value) { nfmt.setParseIntegerOnly(value); }
    public java.math.RoundingMode getRoundingMode() { return nfmt.getRoundingMode(); }
    public void setRoundingMode(java.math.RoundingMode roundingMode) { nfmt.setRoundingMode(roundingMode); }

    public static NumberFormat getInstance() { return new DecimalFormat(); }
    public static NumberFormat getInstance(ULocale locale) { return new DecimalFormat("#,##0.###", DecimalFormatSymbols.getInstance(locale)); }
    public static NumberFormat getInstance(Locale locale) { return new DecimalFormat("#,##0.###", DecimalFormatSymbols.getInstance(locale)); }
    public static NumberFormat getNumberInstance() { return getInstance(); }
    public static NumberFormat getNumberInstance(ULocale locale) { return getInstance(locale); }
    public static NumberFormat getNumberInstance(java.util.Locale locale) { return getInstance(ULocale.forLocale(locale)); }
    public static NumberFormat getIntegerInstance() { DecimalFormat f = new DecimalFormat("#,##0"); return f; }
    public static NumberFormat getIntegerInstance(ULocale locale) { return new DecimalFormat("#,##0", DecimalFormatSymbols.getInstance(locale)); }
    public static NumberFormat getPercentInstance() { return new DecimalFormat("0%"); }
    public static NumberFormat getPercentInstance(ULocale locale) { return new DecimalFormat("0%", DecimalFormatSymbols.getInstance(locale)); }
    public static NumberFormat getCurrencyInstance() { return new DecimalFormat("¤#,##0.00"); }
    public static NumberFormat getCurrencyInstance(ULocale locale) { return new DecimalFormat("¤#,##0.00", DecimalFormatSymbols.getInstance(locale)); }
}
