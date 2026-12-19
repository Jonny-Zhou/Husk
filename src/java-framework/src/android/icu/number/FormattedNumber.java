package android.icu.number;

public final class FormattedNumber {
    public android.icu.util.MeasureUnit getOutputUnit() { return android.icu.util.MeasureUnit.METER; }
    private final String text;
    private final Number number;

    FormattedNumber(String text, Number number) { this.text = text; this.number = number; }

    public Number toNumber() { return number; }
    public int length() { return text.length(); }
    public char charAt(int index) { return text.charAt(index); }

    @Override public String toString() { return text; }
}
