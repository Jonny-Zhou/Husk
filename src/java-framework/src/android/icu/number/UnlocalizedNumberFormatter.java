package android.icu.number;

import android.icu.util.ULocale;

import java.util.Locale;

public final class UnlocalizedNumberFormatter extends NumberFormatterSettings<UnlocalizedNumberFormatter> {
    UnlocalizedNumberFormatter() {}

    public LocalizedNumberFormatter locale(ULocale locale) {
        LocalizedNumberFormatter f = new LocalizedNumberFormatter(locale);
        f.minFraction = minFraction; f.maxFraction = maxFraction; f.grouping = grouping;
        return f;
    }

    public LocalizedNumberFormatter locale(Locale locale) { return locale(ULocale.forLocale(locale)); }
}
