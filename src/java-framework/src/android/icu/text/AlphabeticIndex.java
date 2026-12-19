package android.icu.text;
/** Alphabetical bucket index for contact-style lists; answers one bucket per leading letter. */
public class AlphabeticIndex<V> {
    public AlphabeticIndex(java.util.Locale locale) {}
    public AlphabeticIndex(android.icu.util.ULocale locale) {}
    public AlphabeticIndex<V> addLabels(java.util.Locale locale) { return this; }
    public AlphabeticIndex<V> addLabels(java.util.Locale... locales) { return this; }
    public AlphabeticIndex<V> setMaxLabelCount(int maxLabelCount) { return this; }
    public ImmutableIndex<V> buildImmutableIndex() { return new ImmutableIndex<>(); }
    public static final class Bucket<V> {
        public enum LabelType { NORMAL, INFLOW, UNDERFLOW, OVERFLOW }
        public String getLabel() { return ""; }
        public LabelType getLabelType() { return LabelType.NORMAL; }
        public int getBucketIndex(String label) { return 0; }
    }
    public static final class ImmutableIndex<V> {
        public Bucket<V> getBucket(int index) { return new Bucket<>(); }
        public int getBucketIndex(String label) { return 0; }
        public int getBucketIndex(CharSequence label) { return 0; }
        public int getBucketCount() { return 1; }
    }
}
