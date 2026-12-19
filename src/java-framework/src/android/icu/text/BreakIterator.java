package android.icu.text;

import android.icu.util.ULocale;

import java.text.CharacterIterator;
import java.util.Locale;

/** Minimal icu BreakIterator: character boundaries at every code point; word boundaries at whitespace runs. */
public class BreakIterator {
    public static final int DONE = -1;
    public static final int WORD_NONE = 0, WORD_NONE_LIMIT = 100, WORD_IDEO = 200, WORD_IDEO_LIMIT = 300,
        WORD_KANA = 300, WORD_KANA_LIMIT = 400, WORD_NUMBER = 100, WORD_NUMBER_LIMIT = 200;

    private String text = "";
    private int pos = 0;
    private final boolean wordMode;

    protected BreakIterator(boolean wordMode) { this.wordMode = wordMode; }

    public static BreakIterator getCharacterInstance() { return new BreakIterator(false); }
    public static BreakIterator getCharacterInstance(Locale locale) { return new BreakIterator(false); }
    public static BreakIterator getCharacterInstance(ULocale locale) { return new BreakIterator(false); }
    public static BreakIterator getWordInstance() { return new BreakIterator(true); }
    public static BreakIterator getWordInstance(Locale locale) { return new BreakIterator(true); }
    public static BreakIterator getWordInstance(ULocale locale) { return new BreakIterator(true); }
    public static BreakIterator getLineInstance() { return new BreakIterator(true); }
    public static BreakIterator getLineInstance(Locale locale) { return new BreakIterator(true); }
    public static BreakIterator getLineInstance(ULocale locale) { return new BreakIterator(true); }
    public static BreakIterator getSentenceInstance() { return new BreakIterator(true); }
    public static BreakIterator getSentenceInstance(Locale locale) { return new BreakIterator(true); }
    public static BreakIterator getSentenceInstance(ULocale locale) { return new BreakIterator(true); }

    public void setText(String newText) { text = newText == null ? "" : newText; pos = 0; }
    public void setText(CharacterIterator it) {
        StringBuilder b = new StringBuilder();
        for (char c = it.first(); c != CharacterIterator.DONE; c = it.next()) b.append(c);
        setText(b.toString());
    }
    public CharacterIterator getText() { return new java.text.StringCharacterIterator(text); }

    private boolean boundaryAt(int i) {
        if (i <= 0 || i >= text.length()) return true;
        if (!wordMode) return true;
        char a = text.charAt(i - 1), b = text.charAt(i);
        return Character.isWhitespace(a) != Character.isWhitespace(b)
            || Character.isLetterOrDigit(a) != Character.isLetterOrDigit(b);
    }

    public int first() { pos = 0; return pos; }
    public int last() { pos = text.length(); return pos; }
    public int current() { return pos; }
    public int next() {
        if (pos >= text.length()) return DONE;
        int i = pos + 1;
        while (i < text.length() && !boundaryAt(i)) i++;
        pos = i;
        return pos;
    }
    public int next(int n) {
        int r = current();
        for (int i = 0; i < n; i++) { r = next(); if (r == DONE) break; }
        return r;
    }
    public int previous() {
        if (pos <= 0) return DONE;
        int i = pos - 1;
        while (i > 0 && !boundaryAt(i)) i--;
        pos = i;
        return pos;
    }
    public int following(int offset) {
        pos = Math.max(0, Math.min(offset, text.length()));
        return next();
    }
    public int preceding(int offset) {
        pos = Math.max(0, Math.min(offset, text.length()));
        return previous();
    }
    public boolean isBoundary(int offset) {
        if (offset < 0 || offset > text.length()) return false;
        return boundaryAt(offset);
    }
    public int getRuleStatus() { return WORD_NONE; }
    public int[] getRuleStatusVec() { return new int[] { WORD_NONE }; }

    @Override public Object clone() {
        BreakIterator b = new BreakIterator(wordMode);
        b.text = text;
        b.pos = pos;
        return b;
    }
}
