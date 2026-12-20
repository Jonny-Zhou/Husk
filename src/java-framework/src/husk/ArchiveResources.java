package husk;

import android.content.res.AssetManager;
import android.content.res.Resources.NotFoundException;
import android.content.res.ResTable;
import android.content.res.Resources;
import android.content.res.XmlBlock;
import android.content.res.XmlResourceParser;
import android.util.TypedValue;
import java.io.InputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Another APK's resources, read from its own resources.arsc and files: what getResourcesForApplication answers
 * for a foreign package, so its label and icon resolve against its own table rather than the running app's
 * (whose ids mean something else entirely). Simple values and drawable files resolve; style bags do not (they
 * are not needed to name or draw another package).
 */
public final class ArchiveResources extends Resources {
    private final String mApk;
    private ResTable mTable;
    private boolean mTableTried;
    private ZipFile mZip;

    public ArchiveResources(String apkPath) { this(apkPath, null); }

    public ArchiveResources(String apkPath, android.content.res.Configuration cfg) {
        super(new AssetManager(), null, cfg);
        mApk = apkPath;
        /* The table parses lazily (1.0.32): constructing this for
           every installed APK during a package scan read every
           resources.arsc up front and kept them all resident. */
    }

    private ResTable table() {
        if (!mTableTried) {
            mTableTried = true;
            try {
                byte[] d = readEntry("resources.arsc");
                if (d != null) mTable = new ResTable(d);
            } catch (Throwable t) { android.util.Log.w("Husk", "archive resources: " + mApk + ": " + t); }
        }
        return mTable;
    }

    public String apkPath() { return mApk; }

    /* This APK's own configuration (the device's, or the override it was made with), refreshed
       for the current window like the app's Resources are. */
    private ResTable.Config cfg() { getConfiguration(); return huskConfig(); }

    private synchronized ZipFile zip() throws java.io.IOException {
        if (mZip == null) mZip = new ZipFile(mApk);
        return mZip;
    }

    private byte[] readEntry(String path) {
        try {
            ZipFile z = zip();
            ZipEntry e = z.getEntry(path);
            if (e == null) return null;
            try (InputStream in = z.getInputStream(e)) { java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream(); byte[] buf = new byte[8192]; int n; while ((n = in.read(buf)) > 0) bos.write(buf, 0, n); return bos.toByteArray(); }
        } catch (Exception e) { return null; }
    }

    @Override public boolean huskValue(int id, TypedValue out, boolean resolveRefs) {
        ResTable table = table();
        if (table == null || id == 0) return false;
        ResTable.Config cfg = cfg();
        for (int depth = 0; depth < 20; depth++) {
            ResTable.Entry e = table.find(id, cfg);
            if (e == null) return false;
            out.resourceId = id;
            out.changingConfigurations = 0;
            out.assetCookie = 0;
            out.sourceResourceId = id;
            if (e.complex()) { out.type = TypedValue.TYPE_NULL; out.data = 0; out.string = null; out.density = e.density; return true; }
            table.value(e, out);
            out.resourceId = id;
            if (!resolveRefs || out.type != TypedValue.TYPE_REFERENCE || out.data == 0) return true;
            id = out.data;
        }
        return false;
    }

    @Override public byte[] huskFile(String path, int id) {
        byte[] d = readEntry(path);
        if (d == null) throw new NotFoundException("File " + path + " not found (resource ID #0x" + Integer.toHexString(id) + ")");
        return d;
    }

    @Override public XmlResourceParser huskXml(String path, int id) {
        try {
            XmlBlock.Parser p = new XmlBlock(huskFile(path, id), path).newParser();
            p.mRes = this;
            return p;
        } catch (org.xmlpull.v1.XmlPullParserException e) { throw new NotFoundException(e.getMessage()); }
    }

    @Override public int getIdentifier(String name, String defType, String defPackage) {
        ResTable table = table();
        if (table == null || name == null) return 0;
        String type = defType, entry = name;
        int slash = name.indexOf('/');
        if (slash >= 0) { type = name.substring(0, slash); entry = name.substring(slash + 1); }
        int colon = type != null ? type.indexOf(':') : -1;
        if (colon >= 0) type = type.substring(colon + 1);
        if (type == null) return 0;
        ResTable.Config cfg = cfg();
        for (ResTable.Package p : table.packages) {
            for (int t = 1; t < 256; t++) {
                int base = (p.id << 24) | (t << 16);
                if (!type.equals(table.typeName(base))) continue;
                for (int e = 0; e < 8192; e++) {
                    String k = table.keyName(base | e, cfg);
                    if (k == null) { if (e > 0) break; else continue; }
                    if (k.equals(entry)) return base | e;
                }
            }
        }
        return 0;
    }

    /** The string a resource id names in this APK, or null. */
    public String label(int resId) {
        if (resId == 0) return null;
        TypedValue v = new TypedValue();
        return huskValue(resId, v, true) && v.type == TypedValue.TYPE_STRING && v.string != null ? v.string.toString() : null;
    }
}
