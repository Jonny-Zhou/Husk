package android.icu.text;
/** Maps a date-time skeleton to a concrete pattern for the locale (the benchmark apps build formatters from skeletons). */
public class DateTimePatternGenerator {
    private final android.icu.util.ULocale locale;
    private DateTimePatternGenerator(android.icu.util.ULocale locale) { this.locale = locale; }
    public static DateTimePatternGenerator getInstance() { return new DateTimePatternGenerator(android.icu.util.ULocale.getDefault()); }
    public static DateTimePatternGenerator getInstance(java.util.Locale locale) { return new DateTimePatternGenerator(android.icu.util.ULocale.forLocale(locale)); }
    public static DateTimePatternGenerator getInstance(android.icu.util.ULocale locale) { return new DateTimePatternGenerator(locale); }
    public android.icu.util.ULocale getLocale() { return locale; }
    public String getBestPattern(String skeleton) { return getBestPattern(skeleton, 0); }
    public String getBestPattern(String skeleton, int options) {
        if (skeleton == null || skeleton.isEmpty()) return "yyyy-MM-dd HH:mm";
        StringBuilder p = new StringBuilder();
        boolean hour12 = getDefaultHourCycle() == DateFormat.HourCycle.HOUR_CYCLE_12 || getDefaultHourCycle() == DateFormat.HourCycle.HOUR_CYCLE_11;
        for (int i = 0; i < skeleton.length(); i++) {
            char c = skeleton.charAt(i);
            int j = i; while (j + 1 < skeleton.length() && skeleton.charAt(j + 1) == c) j++;
            int n = j - i + 1; i = j;
            if (p.length() > 0) p.append(' ');
            switch (c) {
                case 'y': p.append(n == 2 ? "yy" : "yyyy"); break;
                case 'M': case 'L': p.append(n >= 4 ? "MMMM" : n == 3 ? "MMM" : "MM"); break;
                case 'd': p.append(n == 1 ? "d" : "dd"); break;
                case 'E': case 'e': p.append(n >= 4 ? "EEEE" : "EEE"); break;
                case 'H': case 'k': p.append("HH"); break;
                case 'h': case 'K': p.append("hh"); break;
                case 'j': p.append(hour12 ? "hh" : "HH"); break;
                case 'm': p.append("mm"); break;
                case 's': p.append("ss"); break;
                case 'a': p.append("a"); break;
                case 'z': case 'Z': case 'v': case 'V': p.append("z"); break;
                default: p.append(c); break;
            }
        }
        return p.toString();
    }
    public String getPatternForSkeleton(String skeleton) { return getBestPattern(skeleton); }
    public DateFormat.HourCycle getDefaultHourCycle() {
        String loc = locale.toLanguageTag();
        return (loc.startsWith("en-US") || loc.startsWith("en_PH") || loc.startsWith("en-PH")) ? DateFormat.HourCycle.HOUR_CYCLE_12 : DateFormat.HourCycle.HOUR_CYCLE_23;
    }
    public String getSkeleton(String pattern) { return pattern; }
    public String getFieldDisplayName(int field, int width) { return ""; }
}
