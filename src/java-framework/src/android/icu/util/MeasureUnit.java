package android.icu.util;
/** ICU measure unit identity (benchmark apps format units through NumberFormatter.unit). */
public class MeasureUnit implements java.io.Serializable {
    private final String type, subType;
    public MeasureUnit(String type, String subType) { this.type = type; this.subType = subType; }
    public String getType() { return type; }
    public String getSubtype() { return subType; }
    public String getIdentifier() { return type + "-" + subType; }
    public static MeasureUnit forIdentifier(String identifier) {
        int i = identifier == null ? -1 : identifier.indexOf('-');
        return i < 0 ? new MeasureUnit("length", "meter") : new MeasureUnit(identifier.substring(0, i), identifier.substring(i + 1));
    }
    public static final MeasureUnit METER = new MeasureUnit("length", "meter");
    public static final MeasureUnit KILOMETER = new MeasureUnit("length", "kilometer");
    public static final MeasureUnit CENTIMETER = new MeasureUnit("length", "centimeter");
    public static final MeasureUnit MILLIMETER = new MeasureUnit("length", "millimeter");
    public static final MeasureUnit MILE = new MeasureUnit("length", "mile");
    public static final MeasureUnit KILOGRAM = new MeasureUnit("mass", "kilogram");
    public static final MeasureUnit GRAM = new MeasureUnit("mass", "gram");
    public static final MeasureUnit SECOND = new MeasureUnit("duration", "second");
    public static final MeasureUnit MINUTE = new MeasureUnit("duration", "minute");
    public static final MeasureUnit HOUR = new MeasureUnit("duration", "hour");
    public static final MeasureUnit DAY = new MeasureUnit("duration", "day");
    public static final MeasureUnit CELSIUS = new MeasureUnit("temperature", "celsius");
    public static final MeasureUnit FAHRENHEIT = new MeasureUnit("temperature", "fahrenheit");
    public static final MeasureUnit PERCENT = new MeasureUnit("concentr", "percent");
    public static final MeasureUnit BYTE = new MeasureUnit("digital", "byte");
    public static final MeasureUnit KILOBYTE = new MeasureUnit("digital", "kilobyte");
    public static final MeasureUnit MEGABYTE = new MeasureUnit("digital", "megabyte");
    public static final MeasureUnit GIGABYTE = new MeasureUnit("digital", "gigabyte");
    public static final MeasureUnit SQUARE_METER = new MeasureUnit("area", "square-meter");
    public static final MeasureUnit LITER = new MeasureUnit("volume", "liter");
    @Override public String toString() { return getIdentifier(); }
    @Override public boolean equals(Object o) { return o instanceof MeasureUnit && getIdentifier().equals(((MeasureUnit) o).getIdentifier()); }
    @Override public int hashCode() { return getIdentifier().hashCode(); }
}
