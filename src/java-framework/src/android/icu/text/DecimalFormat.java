package android.icu.text;

import java.text.ParseException;
import java.text.ParsePosition;

/** Minimal icu DecimalFormat over java.text.DecimalFormat. */
public class DecimalFormat extends NumberFormat {
    private final java.text.DecimalFormat fmt;

    public DecimalFormat() { fmt = new java.text.DecimalFormat(); }
    public DecimalFormat(String pattern) { fmt = new java.text.DecimalFormat(pattern); }
    public DecimalFormat(String pattern, DecimalFormatSymbols symbols) { fmt = new java.text.DecimalFormat(pattern, symbols.syms); }

    @Override public StringBuffer format(Object obj, StringBuffer toAppendTo, java.text.FieldPosition pos) {
        return fmt.format(obj, toAppendTo, pos);
    }
    @Override public Object parseObject(String source, ParsePosition pos) { return fmt.parse(source, pos); }

    public String format(double number) { return fmt.format(number); }
    public String format(long number) { return fmt.format(number); }
    public StringBuffer format(double number, StringBuffer toAppendTo, java.text.FieldPosition pos) {
        return fmt.format(number, toAppendTo, pos);
    }
    public StringBuffer format(long number, StringBuffer toAppendTo, java.text.FieldPosition pos) {
        return fmt.format(number, toAppendTo, pos);
    }
    public Number parse(String text) throws ParseException { return fmt.parse(text); }
    public Number parse(String text, ParsePosition pos) { return fmt.parse(text, pos); }
    public void applyPattern(String pattern) { fmt.applyPattern(pattern); }
    public void applyLocalizedPattern(String pattern) { fmt.applyLocalizedPattern(pattern); }
    public String toPattern() { return fmt.toPattern(); }
    public String toLocalizedPattern() { return fmt.toLocalizedPattern(); }
    public DecimalFormatSymbols getDecimalFormatSymbols() { return new DecimalFormatSymbols(fmt.getDecimalFormatSymbols()); }
    public void setDecimalFormatSymbols(DecimalFormatSymbols symbols) { fmt.setDecimalFormatSymbols(symbols.syms); }
    public int getGroupingSize() { return fmt.getGroupingSize(); }
    public void setGroupingSize(int newValue) { fmt.setGroupingSize(newValue); }
    public boolean isGroupingUsed() { return fmt.isGroupingUsed(); }
    public void setGroupingUsed(boolean newValue) { fmt.setGroupingUsed(newValue); }
    public int getMaximumIntegerDigits() { return fmt.getMaximumIntegerDigits(); }
    public void setMaximumIntegerDigits(int newValue) { fmt.setMaximumIntegerDigits(newValue); }
    public int getMinimumIntegerDigits() { return fmt.getMinimumIntegerDigits(); }
    public void setMinimumIntegerDigits(int newValue) { fmt.setMinimumIntegerDigits(newValue); }
    public int getMaximumFractionDigits() { return fmt.getMaximumFractionDigits(); }
    public void setMaximumFractionDigits(int newValue) { fmt.setMaximumFractionDigits(newValue); }
    public int getMinimumFractionDigits() { return fmt.getMinimumFractionDigits(); }
    public void setMinimumFractionDigits(int newValue) { fmt.setMinimumFractionDigits(newValue); }
    public boolean isParseBigDecimal() { return fmt.isParseBigDecimal(); }
    public void setParseBigDecimal(boolean newValue) { fmt.setParseBigDecimal(newValue); }
    public int getMultiplier() { return fmt.getMultiplier(); }
    public void setMultiplier(int newValue) { fmt.setMultiplier(newValue); }
    public String getPositivePrefix() { return fmt.getPositivePrefix(); }
    public void setPositivePrefix(String newValue) { fmt.setPositivePrefix(newValue); }
    public String getNegativePrefix() { return fmt.getNegativePrefix(); }
    public void setNegativePrefix(String newValue) { fmt.setNegativePrefix(newValue); }
    public String getPositiveSuffix() { return fmt.getPositiveSuffix(); }
    public void setPositiveSuffix(String newValue) { fmt.setPositiveSuffix(newValue); }
    public String getNegativeSuffix() { return fmt.getNegativeSuffix(); }
    public void setNegativeSuffix(String newValue) { fmt.setNegativeSuffix(newValue); }
    public java.math.RoundingMode getRoundingMode() { return fmt.getRoundingMode(); }
    public void setRoundingMode(java.math.RoundingMode roundingMode) { fmt.setRoundingMode(roundingMode); }

    @Override public Object clone() { return new DecimalFormat(fmt.toPattern(), new DecimalFormatSymbols(fmt.getDecimalFormatSymbols())); }
}
