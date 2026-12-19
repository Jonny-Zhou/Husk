package android.icu.text;

import java.text.FieldPosition;
import java.text.ParseException;
import java.text.ParsePosition;

/** Minimal icu Format base. */
public abstract class Format implements Cloneable {
    public abstract StringBuffer format(Object obj, StringBuffer toAppendTo, FieldPosition pos);
    public final String format(Object obj) {
        return format(obj, new StringBuffer(), new FieldPosition(0)).toString();
    }
    public abstract Object parseObject(String source, ParsePosition pos);
    public Object parseObject(String source) throws ParseException {
        ParsePosition pos = new ParsePosition(0);
        Object result = parseObject(source, pos);
        if (pos.getIndex() == 0) throw new ParseException("Unparseable date: \"" + source + "\"", pos.getErrorIndex());
        return result;
    }

    @Override public Object clone() {
        try { return super.clone(); } catch (CloneNotSupportedException e) { throw new InternalError(e); }
    }
}
