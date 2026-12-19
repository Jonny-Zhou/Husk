package android.icu.number;

import android.icu.util.ULocale;

public final class LocalizedNumberFormatter extends NumberFormatterSettings<LocalizedNumberFormatter> {
    LocalizedNumberFormatter(ULocale locale) { this.locale = locale; }

    public FormattedNumber format(double number) {
        return new FormattedNumber(makeFormat().format(number), Double.valueOf(number));
    }

    public FormattedNumber format(long number) {
        return new FormattedNumber(makeFormat().format(number), Long.valueOf(number));
    }

    public FormattedNumber format(java.math.BigDecimal number) {
        return new FormattedNumber(makeFormat().format(number), number);
    }
}
