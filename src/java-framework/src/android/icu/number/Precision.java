package android.icu.number;

public final class Precision {
    final int minFraction, maxFraction;

    private Precision(int min, int max) { minFraction = min; maxFraction = max; }

    public static Precision integer() { return new Precision(0, 0); }
    public static Precision fixedFraction(int fractionPlaces) { return new Precision(fractionPlaces, fractionPlaces); }
    public static Precision maxFraction(int maxFractionPlaces) { return new Precision(0, maxFractionPlaces); }
    public static Precision minFraction(int minFractionPlaces) { return new Precision(minFractionPlaces, Math.max(minFractionPlaces, 3)); }
    public static Precision minMaxFraction(int minFractionPlaces, int maxFractionPlaces) { return new Precision(minFractionPlaces, maxFractionPlaces); }
    public static Precision fixedSignificantDigits(int significantDigits) { return new Precision(0, significantDigits); }
    public static Precision maxSignificantDigits(int maxSignificantDigits) { return new Precision(0, maxSignificantDigits); }
    public static Precision minSignificantDigits(int minSignificantDigits) { return new Precision(0, minSignificantDigits); }
    public static Precision minMaxSignificantDigits(int minSignificantDigits, int maxSignificantDigits) { return new Precision(0, maxSignificantDigits); }
    public static Precision increment(double increment) { return new Precision(0, 3); }
    public static Precision increment(java.math.BigDecimal increment) { return new Precision(0, 3); }
    public static Precision currency(Object currencyUsage) { return new Precision(2, 2); }
    public static Precision unlimited() { return new Precision(0, 999); }

    public Precision withMinFraction(int minFractionPlaces) { return new Precision(minFractionPlaces, maxFraction); }
    public Precision withMaxFraction(int maxFractionPlaces) { return new Precision(minFraction, maxFractionPlaces); }
    public Precision withSignificantDigits(int minSignificantDigits, int maxSignificantDigits) { return this; }
}
