package android.icu.number;

import android.icu.util.ULocale;

import java.util.Locale;

/** Shared fluent settings for the minimal NumberFormatter implementation. */
public abstract class NumberFormatterSettings<T extends NumberFormatterSettings<T>> {
    int minFraction = 0, maxFraction = 3;
    boolean grouping = true;
    ULocale locale = ULocale.getDefault();

    @SuppressWarnings("unchecked")
    protected T self() { return (T) this; }

    public T precision(Precision precision) {
        if (precision != null) { minFraction = precision.minFraction; maxFraction = precision.maxFraction; }
        return self();
    }

    public T grouping(Object grouping) { return self(); }
    public T roundingMode(java.math.RoundingMode mode) { return self(); }
    public T integerWidth(Object width) { return self(); }
    public T unit(Object unit) { return self(); }
    public T notation(Object notation) { return self(); }
    public T sign(Object sign) { return self(); }
    public T decimal(Object decimal) { return self(); }
    public T symbols(Object symbols) { return self(); }
    public T scale(Object scale) { return self(); }
    public T threshold(Object threshold) { return self(); }

    java.text.NumberFormat makeFormat() {
        java.text.NumberFormat f = java.text.NumberFormat.getNumberInstance(locale.toLocale());
        f.setMinimumFractionDigits(minFraction);
        f.setMaximumFractionDigits(maxFraction);
        f.setGroupingUsed(grouping);
        return f;
    }
}
