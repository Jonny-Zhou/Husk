package husk;

import android.database.Cursor;
import android.database.MatrixCursor;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;
import android.provider.DocumentsProvider;
import java.io.File;
import java.io.FileNotFoundException;
import java.util.ArrayList;
import java.util.Collections;

/** The external-storage documents provider (com.android.externalstorage.documents): the
 * shared storage a file manager browses, as real files. One root, "primary", whose
 * document ids are "primary:<path under the external storage root>" -- the platform's own
 * scheme, so URIs a file manager builds (or persists) name the same files here. */
public final class ExternalDocs extends DocumentsProvider {
    public static final String ROOT_ID = DocumentsContract.EXTERNAL_STORAGE_PRIMARY_EMULATED_ROOT_ID;   /* "primary" */
    private static final String PREFIX = ROOT_ID + ":";

    private static File rootDir() {
        File f = android.os.Environment.getExternalStorageDirectory();
        f.mkdirs();
        return f;
    }
    private static String docIdFor(File f) {
        String root = rootDir().getPath();
        String path = f.getPath();
        if (path.equals(root)) return PREFIX;
        if (path.startsWith(root + "/")) return PREFIX + path.substring(root.length() + 1);
        return PREFIX + f.getName();
    }
    private static File fileForDocId(String documentId) throws FileNotFoundException {
        if (documentId == null || !documentId.startsWith(PREFIX)) throw new FileNotFoundException("Invalid document id: " + documentId);
        String rel = documentId.substring(PREFIX.length());
        File root = rootDir();
        File f = rel.isEmpty() ? root : new File(root, rel);
        /* a document id names a file under the root, never outside it */
        String rootPath = root.getPath(), path = f.getPath();
        if (!path.equals(rootPath) && !path.startsWith(rootPath + "/")) throw new FileNotFoundException("Invalid document id: " + documentId);
        return f;
    }
    private static String mimeOf(File f) {
        if (f.isDirectory()) return DocumentsContract.Document.MIME_TYPE_DIR;
        String name = f.getName().toLowerCase(java.util.Locale.ROOT);
        if (name.endsWith(".apk")) return "application/vnd.android.package-archive";
        int dot = name.lastIndexOf('.');
        String mime = dot >= 0 ? android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substring(dot + 1)) : null;
        return mime != null ? mime : "application/octet-stream";
    }
    private static int flagsOf(File f) {
        int flags = DocumentsContract.Document.FLAG_SUPPORTS_DELETE | DocumentsContract.Document.FLAG_SUPPORTS_RENAME
            | DocumentsContract.Document.FLAG_SUPPORTS_MOVE | DocumentsContract.Document.FLAG_SUPPORTS_COPY
            | DocumentsContract.Document.FLAG_SUPPORTS_REMOVE;
        if (f.isDirectory()) flags |= DocumentsContract.Document.FLAG_DIR_SUPPORTS_CREATE;
        else flags |= DocumentsContract.Document.FLAG_SUPPORTS_WRITE;
        return flags;
    }
    private static void addRow(MatrixCursor c, String[] cols, File f) {
        Object[] row = new Object[cols.length];
        for (int i = 0; i < cols.length; i++) {
            switch (cols[i]) {
            case DocumentsContract.Document.COLUMN_DOCUMENT_ID: row[i] = docIdFor(f); break;
            case DocumentsContract.Document.COLUMN_MIME_TYPE: row[i] = mimeOf(f); break;
            case DocumentsContract.Document.COLUMN_DISPLAY_NAME: row[i] = f.equals(rootDir()) ? "Internal storage" : f.getName(); break;
            case DocumentsContract.Document.COLUMN_LAST_MODIFIED: row[i] = f.lastModified(); break;
            case DocumentsContract.Document.COLUMN_FLAGS: row[i] = flagsOf(f); break;
            case DocumentsContract.Document.COLUMN_SIZE: row[i] = f.isDirectory() ? null : f.length(); break;
            case DocumentsContract.Document.COLUMN_ICON: row[i] = 0; break;
            default: row[i] = null; break;
            }
        }
        c.addRow(row);
    }
    private static String[] cols(String[] projection, String[] defaults) { return projection != null ? projection : defaults; }

    @Override public Cursor queryRoots(String[] projection) {
        String[] c = cols(projection, DEFAULT_ROOT_PROJECTION);
        MatrixCursor out = new MatrixCursor(c);
        File root = rootDir();
        Object[] row = new Object[c.length];
        for (int i = 0; i < c.length; i++) {
            switch (c[i]) {
            case DocumentsContract.Root.COLUMN_ROOT_ID: row[i] = ROOT_ID; break;
            case DocumentsContract.Root.COLUMN_DOCUMENT_ID: row[i] = PREFIX; break;
            case DocumentsContract.Root.COLUMN_TITLE: row[i] = "Internal storage"; break;
            case DocumentsContract.Root.COLUMN_FLAGS: row[i] = DocumentsContract.Root.FLAG_LOCAL_ONLY
                | DocumentsContract.Root.FLAG_SUPPORTS_CREATE | DocumentsContract.Root.FLAG_SUPPORTS_IS_CHILD
                | DocumentsContract.Root.FLAG_SUPPORTS_SEARCH | DocumentsContract.Root.FLAG_SUPPORTS_RECENTS; break;
            case DocumentsContract.Root.COLUMN_MIME_TYPES: row[i] = "*/*"; break;
            case DocumentsContract.Root.COLUMN_AVAILABLE_BYTES: row[i] = root.getUsableSpace(); break;
            case DocumentsContract.Root.COLUMN_CAPACITY_BYTES: row[i] = root.getTotalSpace(); break;
            case DocumentsContract.Root.COLUMN_ICON: row[i] = 0; break;
            default: row[i] = null; break;
            }
        }
        out.addRow(row);
        return out;
    }
    @Override public Cursor queryDocument(String documentId, String[] projection) throws FileNotFoundException {
        File f = fileForDocId(documentId);
        if (!f.exists()) throw new FileNotFoundException(documentId);
        String[] c = cols(projection, DEFAULT_DOCUMENT_PROJECTION);
        MatrixCursor out = new MatrixCursor(c);
        addRow(out, c, f);
        return out;
    }
    @Override public Cursor queryChildDocuments(String parentDocumentId, String[] projection, String sortOrder) throws FileNotFoundException {
        return children(parentDocumentId, projection, null);
    }
    @Override public Cursor queryChildDocuments(String parentDocumentId, String[] projection, Bundle queryArgs, CancellationSignal signal) throws FileNotFoundException {
        return children(parentDocumentId, projection, queryArgs);
    }
    private Cursor children(String parentDocumentId, String[] projection, Bundle queryArgs) throws FileNotFoundException {
        File dir = fileForDocId(parentDocumentId);
        if (!dir.isDirectory()) throw new FileNotFoundException(parentDocumentId);
        String[] c = cols(projection, DEFAULT_DOCUMENT_PROJECTION);
        MatrixCursor out = new MatrixCursor(c);
        File[] kids = dir.listFiles();
        ArrayList<File> files = new ArrayList<>();
        if (kids != null) for (File k : kids) if (matchesArgs(k, queryArgs)) files.add(k);
        Collections.sort(files, (x, y) -> {
            if (x.isDirectory() != y.isDirectory()) return x.isDirectory() ? -1 : 1;
            return x.getName().compareToIgnoreCase(y.getName());
        });
        for (File f : files) addRow(out, c, f);
        return out;
    }
    private static boolean matchesArgs(File f, Bundle args) {
        if (args == null) return true;
        String name = args.getString(DocumentsContract.QUERY_ARG_DISPLAY_NAME);
        if (name != null && !f.getName().toLowerCase(java.util.Locale.ROOT).contains(name.toLowerCase(java.util.Locale.ROOT))) return false;
        String[] mimes = args.getStringArray(DocumentsContract.QUERY_ARG_MIME_TYPES);
        if (mimes != null && mimes.length > 0 && !f.isDirectory()) {
            String mime = mimeOf(f);
            boolean hit = false;
            for (String m : mimes) if (m != null && (m.equals("*/*") || m.equals(mime) || (m.endsWith("/*") && mime.startsWith(m.substring(0, m.length() - 1))))) hit = true;
            if (!hit) return false;
        }
        long sizeOver = args.getLong(DocumentsContract.QUERY_ARG_FILE_SIZE_OVER, -1);
        if (sizeOver >= 0 && !f.isDirectory() && f.length() <= sizeOver) return false;
        long after = args.getLong(DocumentsContract.QUERY_ARG_LAST_MODIFIED_AFTER, -1);
        if (after >= 0 && f.lastModified() <= after) return false;
        return true;
    }
    @Override public Cursor querySearchDocuments(String rootId, String query, String[] projection) {
        String[] c = cols(projection, DEFAULT_DOCUMENT_PROJECTION);
        MatrixCursor out = new MatrixCursor(c);
        if (query == null || query.isEmpty()) return out;
        String q = query.toLowerCase(java.util.Locale.ROOT);
        ArrayList<File> hits = new ArrayList<>();
        walk(rootDir(), 0, new int[] { 0 }, f -> {
            if (f.getName().toLowerCase(java.util.Locale.ROOT).contains(q)) hits.add(f);
        });
        for (File f : hits) addRow(out, c, f);
        return out;
    }
    @Override public Cursor queryRecentDocuments(String rootId, String[] projection) {
        String[] c = cols(projection, DEFAULT_DOCUMENT_PROJECTION);
        MatrixCursor out = new MatrixCursor(c);
        ArrayList<File> all = new ArrayList<>();
        walk(rootDir(), 0, new int[] { 0 }, f -> { if (!f.isDirectory()) all.add(f); });
        Collections.sort(all, (x, y) -> Long.compare(y.lastModified(), x.lastModified()));
        for (int i = 0; i < Math.min(all.size(), 100); i++) addRow(out, c, all.get(i));
        return out;
    }
    private interface WalkSink { void take(File f); }
    private static void walk(File dir, int depth, int[] budget, WalkSink sink) {
        if (depth > 8 || budget[0] > 5000) return;
        File[] kids = dir.listFiles();
        if (kids == null) return;
        for (File k : kids) {
            if (++budget[0] > 5000) return;
            sink.take(k);
            if (k.isDirectory()) walk(k, depth + 1, budget, sink);
        }
    }
    @Override public ParcelFileDescriptor openDocument(String documentId, String mode, CancellationSignal signal) throws FileNotFoundException {
        File f = fileForDocId(documentId);
        if (!f.exists()) throw new FileNotFoundException(documentId);
        if (f.isDirectory()) throw new FileNotFoundException(documentId + " is a directory");
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.parseMode(mode));
    }
    @Override public android.content.res.AssetFileDescriptor openDocumentThumbnail(String documentId, android.graphics.Point sizeHint, CancellationSignal signal) throws FileNotFoundException {
        File f = fileForDocId(documentId);
        String mime = mimeOf(f);
        if (!mime.startsWith("image/")) throw new FileNotFoundException("No thumbnail for " + documentId);
        return new android.content.res.AssetFileDescriptor(
            ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY), 0, f.length());
    }
    private static File unique(File dir, String displayName, String mimeType) {
        String name = displayName != null && !displayName.isEmpty() ? displayName : "Untitled";
        File f = new File(dir, name);
        if (!f.exists()) return f;
        int dot = name.lastIndexOf('.');
        String stem = dot > 0 ? name.substring(0, dot) : name, ext = dot > 0 ? name.substring(dot) : "";
        for (int i = 1; ; i++) {
            f = new File(dir, stem + " (" + i + ")" + ext);
            if (!f.exists()) return f;
        }
    }
    @Override public String createDocument(String parentDocumentId, String mimeType, String displayName) throws FileNotFoundException {
        File dir = fileForDocId(parentDocumentId);
        if (!dir.isDirectory()) throw new FileNotFoundException(parentDocumentId);
        File f = unique(dir, displayName, mimeType);
        boolean ok;
        try { ok = DocumentsContract.Document.MIME_TYPE_DIR.equals(mimeType) ? f.mkdir() : f.createNewFile(); }
        catch (Exception e) { ok = false; }
        if (!ok) throw new FileNotFoundException("Could not create " + displayName);
        android.util.Log.i("Husk", "mt128: documents create " + docIdFor(f));
        return docIdFor(f);
    }
    private static boolean deleteTree(File f) {
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteTree(k);
        return f.delete();
    }
    @Override public void deleteDocument(String documentId) throws FileNotFoundException {
        File f = fileForDocId(documentId);
        if (!f.exists()) throw new FileNotFoundException(documentId);
        if (f.equals(rootDir())) throw new FileNotFoundException("The root cannot be deleted");
        if (!deleteTree(f)) throw new FileNotFoundException("Could not delete " + documentId);
        android.util.Log.i("Husk", "mt128: documents delete " + documentId);
    }
    @Override public String renameDocument(String documentId, String displayName) throws FileNotFoundException {
        File f = fileForDocId(documentId);
        if (!f.exists()) throw new FileNotFoundException(documentId);
        if (displayName == null || displayName.isEmpty() || displayName.contains("/")) throw new FileNotFoundException("Bad name: " + displayName);
        File target = new File(f.getParentFile(), displayName);
        if (target.exists() && !target.equals(f)) target = unique(f.getParentFile(), displayName, null);
        if (!f.renameTo(target)) throw new FileNotFoundException("Could not rename " + documentId);
        android.util.Log.i("Husk", "mt128: documents rename " + documentId + " -> " + docIdFor(target));
        return docIdFor(target);
    }
    private static boolean copyTree(File from, File to) {
        if (from.isDirectory()) {
            if (!to.mkdirs() && !to.isDirectory()) return false;
            File[] kids = from.listFiles();
            if (kids != null) for (File k : kids) if (!copyTree(k, new File(to, k.getName()))) return false;
            return true;
        }
        try (java.io.FileInputStream in = new java.io.FileInputStream(from); java.io.FileOutputStream out = new java.io.FileOutputStream(to)) {
            byte[] buf = new byte[65536];
            int r;
            while ((r = in.read(buf)) > 0) out.write(buf, 0, r);
            out.getFD().sync();
            return true;
        } catch (Exception e) { return false; }
    }
    @Override public String copyDocument(String sourceDocumentId, String targetParentDocumentId) throws FileNotFoundException {
        File src = fileForDocId(sourceDocumentId), dir = fileForDocId(targetParentDocumentId);
        if (!src.exists()) throw new FileNotFoundException(sourceDocumentId);
        if (!dir.isDirectory()) throw new FileNotFoundException(targetParentDocumentId);
        File target = unique(dir, src.getName(), null);
        if (!copyTree(src, target)) throw new FileNotFoundException("Could not copy " + sourceDocumentId);
        android.util.Log.i("Husk", "mt128: documents copy " + sourceDocumentId + " -> " + docIdFor(target));
        return docIdFor(target);
    }
    @Override public String moveDocument(String sourceDocumentId, String sourceParentDocumentId, String targetParentDocumentId) throws FileNotFoundException {
        File src = fileForDocId(sourceDocumentId), dir = fileForDocId(targetParentDocumentId);
        if (!src.exists()) throw new FileNotFoundException(sourceDocumentId);
        if (!dir.isDirectory()) throw new FileNotFoundException(targetParentDocumentId);
        File target = new File(dir, src.getName());
        if (target.exists() && !target.equals(src)) target = unique(dir, src.getName(), null);
        if (!src.renameTo(target)) {
            if (!copyTree(src, target) || !deleteTree(src)) throw new FileNotFoundException("Could not move " + sourceDocumentId);
        }
        android.util.Log.i("Husk", "mt128: documents move " + sourceDocumentId + " -> " + docIdFor(target));
        return docIdFor(target);
    }
    @Override public void removeDocument(String documentId, String parentDocumentId) throws FileNotFoundException {
        if (parentDocumentId != null && !isChildDocument(parentDocumentId, documentId))
            throw new FileNotFoundException(documentId + " is not a child of " + parentDocumentId);
        deleteDocument(documentId);
    }
    @Override public boolean isChildDocument(String parentDocumentId, String documentId) {
        try {
            File parent = fileForDocId(parentDocumentId), child = fileForDocId(documentId);
            String pp = parent.getPath(), cp = child.getPath();
            return cp.equals(pp) || cp.startsWith(pp + "/");
        } catch (FileNotFoundException e) { return false; }
    }
    @Override public DocumentsContract.Path findDocumentPath(String parentDocumentId, String childDocumentId) throws FileNotFoundException {
        File f = fileForDocId(childDocumentId);
        String root = rootDir().getPath();
        ArrayList<String> path = new ArrayList<>();
        path.add(PREFIX);
        String rel = f.getPath().equals(root) ? "" : f.getPath().substring(root.length() + 1);
        if (!rel.isEmpty()) {
            StringBuilder cur = new StringBuilder();
            for (String seg : rel.split("/")) {
                if (cur.length() > 0) cur.append('/');
                cur.append(seg);
                path.add(PREFIX + cur);
            }
        }
        return new DocumentsContract.Path(ROOT_ID, path);
    }
    @Override public Bundle getDocumentMetadata(String documentId) throws FileNotFoundException {
        File f = fileForDocId(documentId);
        if (!f.exists()) throw new FileNotFoundException(documentId);
        Bundle out = new Bundle();
        ArrayList<String> types = new ArrayList<>();
        if (f.isDirectory()) {
            long[] countSize = new long[2];
            walk(f, 0, new int[] { 0 }, k -> { countSize[0]++; if (!k.isDirectory()) countSize[1] += k.length(); });
            out.putLong(DocumentsContract.METADATA_TREE_COUNT, countSize[0]);
            out.putLong(DocumentsContract.METADATA_TREE_SIZE, countSize[1]);
            types.add(DocumentsContract.METADATA_TREE_COUNT);
            types.add(DocumentsContract.METADATA_TREE_SIZE);
        }
        out.putStringArrayList(DocumentsContract.METADATA_TYPES, types);
        return out;
    }
}
