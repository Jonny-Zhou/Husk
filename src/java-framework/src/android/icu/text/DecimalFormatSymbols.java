package android.icu.text;

import android.icu.util.ULocale;

import java.util.Locale;

/** Minimal icu DecimalFormatSymbols over java.text.DecimalFormatSymbols. */
public class DecimalFormatSymbols {
    final java.text.DecimalFormatSymbols syms;

    public DecimalFormatSymbols() { syms = new java.text.DecimalFormatSymbols(); }
    public DecimalFormatSymbols(ULocale locale) { syms = new java.text.DecimalFormatSymbols(locale.toLocale()); }
    public DecimalFormatSymbols(Locale locale) { syms = new java.text.DecimalFormatSymbols(locale); }
    DecimalFormatSymbols(java.text.DecimalFormatSymbols s) { syms = s; }

    public static DecimalFormatSymbols getInstance() { return new DecimalFormatSymbols(); }
    public static DecimalFormatSymbols getInstance(ULocale locale) { return new DecimalFormatSymbols(locale); }
    public static DecimalFormatSymbols getInstance(Locale locale) { return new DecimalFormatSymbols(locale); }

    public char getDecimalSeparator() { return syms.getDecimalSeparator(); }
    public void setDecimalSeparator(char value) { syms.setDecimalSeparator(value); }
    public char getGroupingSeparator() { return syms.getGroupingSeparator(); }
    public void setGroupingSeparator(char value) { syms.setGroupingSeparator(value); }
    public char getMinusSign() { return syms.getMinusSign(); }
    public void setMinusSign(char value) { syms.setMinusSign(value); }
    private char plusSign = '+';
    public char getPlusSign() { return plusSign; }
    public void setPlusSign(char value) { plusSign = value; }
    public char getPercent() { return syms.getPercent(); }
    public void setPercent(char value) { syms.setPercent(value); }
    public char getPerMill() { return syms.getPerMill(); }
    public void setPerMill(char value) { syms.setPerMill(value); }
    public char getZeroDigit() { return syms.getZeroDigit(); }
    public void setZeroDigit(char value) { syms.setZeroDigit(value); }
    public String getCurrencySymbol() { return syms.getCurrencySymbol(); }
    public void setCurrencySymbol(String value) { syms.setCurrencySymbol(value); }
    public String getInfinity() { return syms.getInfinity(); }
    public void setInfinity(String value) { syms.setInfinity(value); }
    public String getNaN() { return syms.getNaN(); }
    public void setNaN(String value) { syms.setNaN(value); }
    public String getExponentSeparator() { return syms.getExponentSeparator(); }
    public void setExponentSeparator(String value) { syms.setExponentSeparator(value); }
    public ULocale getULocale() { return ULocale.getDefault(); }

    @Override public boolean equals(Object o) { return o instanceof DecimalFormatSymbols && syms.equals(((DecimalFormatSymbols) o).syms); }
    @Override public int hashCode() { return syms.hashCode(); }
    @Override public Object clone() { return new DecimalFormatSymbols((java.text.DecimalFormatSymbols) syms.clone()); }
    public String[] getDigitStrings() { String[] d = new String[10]; for (int i = 0; i < 10; i++) d[i] = String.valueOf(i); return d; }
}
