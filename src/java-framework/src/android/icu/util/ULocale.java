package android.icu.util;

import java.util.Locale;

/** Minimal ULocale over java.util.Locale: the calls apps make (language tags, defaults, display names). */
public final class ULocale {
    private final Locale locale;

    public ULocale(String languageTag) { locale = Locale.forLanguageTag(languageTag.replace('_', '-')); }
    public ULocale(String language, String country) { locale = new Locale(language, country); }
    public ULocale(String language, String country, String variant) { locale = new Locale(language, country, variant); }
    ULocale(Locale l) { locale = l; }

    public Locale toLocale() { return locale; }
    public String getLanguage() { return locale.getLanguage(); }
    public String getCountry() { return locale.getCountry(); }
    public String getVariant() { return locale.getVariant(); }
    public String getScript() { return locale.getScript(); }
    public String getBaseName() { return locale.toLanguageTag(); }
    public String toLanguageTag() { return locale.toLanguageTag(); }
    public String getDisplayName() { return locale.getDisplayName(); }
    public String getDisplayName(ULocale inLocale) { return locale.getDisplayName(inLocale.locale); }
    public String getDisplayLanguage() { return locale.getDisplayLanguage(); }
    public String getDisplayLanguage(ULocale inLocale) { return locale.getDisplayLanguage(inLocale.locale); }
    public String getDisplayCountry() { return locale.getDisplayCountry(); }
    public String getDisplayCountry(ULocale inLocale) { return locale.getDisplayCountry(inLocale.locale); }
    public boolean isRightToLeft() { return false; }

    public static ULocale getDefault() { return new ULocale(Locale.getDefault()); }
    public static ULocale forLanguageTag(String tag) { return new ULocale(Locale.forLanguageTag(tag)); }
    public static ULocale forLocale(Locale l) { return new ULocale(l); }
    public static ULocale[] getAvailableLocales() {
        Locale[] ls = Locale.getAvailableLocales();
        ULocale[] out = new ULocale[ls.length];
        for (int i = 0; i < ls.length; i++) out[i] = new ULocale(ls[i]);
        return out;
    }

    public static final ULocale ROOT = new ULocale(Locale.ROOT);
    public static final ULocale ENGLISH = new ULocale(Locale.ENGLISH);
    public static final ULocale CHINESE = new ULocale(Locale.CHINESE);
    public static final ULocale SIMPLIFIED_CHINESE = new ULocale(Locale.SIMPLIFIED_CHINESE);
    public static final ULocale TRADITIONAL_CHINESE = new ULocale(Locale.TRADITIONAL_CHINESE);


    public String getName() { return locale.toString(); }
    public String getDisplayScript() { return locale.getDisplayScript(); }
    public String getDisplayScript(ULocale inLocale) { return locale.getDisplayScript(inLocale.locale); }
    public String getDisplayVariant() { return locale.getDisplayVariant(); }
    public String getDisplayVariant(ULocale inLocale) { return locale.getDisplayVariant(inLocale.locale); }
    public String getISO3Language() { return locale.getISO3Language(); }
    public String getISO3Country() { return locale.getISO3Country(); }
    public String getExtension(char key) { String e = locale.getExtension(key); return e == null ? "" : e; }
    public java.util.Set<Character> getExtensionKeys() { return locale.getExtensionKeys(); }
    public boolean hasExtension(char key) { return locale.getExtensionKeys().contains(key); }
    public String getKeywordValue(String keyword) { String e = locale.getExtension('u'); return e == null ? null : e; }
    public java.util.Iterator<String> getKeywords() {
        String e = locale.getExtension('u');
        java.util.List<String> keys = new java.util.ArrayList<>();
        if (e != null) {
            String[] parts = e.split("-");
            for (int i = 0; i + 1 < parts.length; i += 2) keys.add(parts[i]);
        }
        return keys.iterator();
    }
    /** ICU acceptLanguage: index into acceptList of the first entry whose language matches an available one, -1 when none. */
    public static int acceptLanguage(String[] acceptList, String[] availableList, boolean[] fallback) {
        if (fallback != null && fallback.length > 0) fallback[0] = false;
        if (acceptList == null || availableList == null) return -1;
        for (int i = 0; i < acceptList.length; i++) {
            String a = acceptList[i] == null ? "" : acceptList[i].replace('_', '-').toLowerCase(java.util.Locale.ROOT);
            String lang = a.split("-")[0];
            for (String av : availableList) {
                String v = av == null ? "" : av.replace('_', '-').toLowerCase(java.util.Locale.ROOT);
                if (v.equals(a) || v.split("-")[0].equals(lang)) return i;
            }
        }
        if (fallback != null && fallback.length > 0) fallback[0] = true;
        return acceptList.length > 0 ? 0 : -1;
    }
    public static void setDefault(ULocale locale) { Locale.setDefault(locale.locale); }
    public static ULocale getDefault(Category category) { return new ULocale(Locale.getDefault(Locale.Category.valueOf(category.name()))); }
    public enum Category { DISPLAY, FORMAT }

    @Override public boolean equals(Object o) { return o instanceof ULocale && locale.equals(((ULocale) o).locale); }
    @Override public int hashCode() { return locale.hashCode(); }
    @Override public String toString() { return locale.toString(); }
    public static ULocale addLikelySubtags(ULocale locale) { return locale; }
    public static ULocale minimizeSubtags(ULocale locale) { return locale; }
}
