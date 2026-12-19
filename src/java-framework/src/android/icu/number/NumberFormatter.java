package android.icu.number;

import android.icu.util.ULocale;

import java.util.Locale;

/** Minimal fluent NumberFormatter: locale + precision + grouping, formatting through java.text. */
public final class NumberFormatter {
    private NumberFormatter() {}

    public static UnlocalizedNumberFormatter with() { return new UnlocalizedNumberFormatter(); }
    public static LocalizedNumberFormatter withLocale(ULocale locale) { return new LocalizedNumberFormatter(locale); }
    public static LocalizedNumberFormatter withLocale(Locale locale) { return new LocalizedNumberFormatter(ULocale.forLocale(locale)); }
}
