package android.provider;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.ParcelFileDescriptor;
import java.io.FileNotFoundException;
import java.util.List;

/** A documents provider: roots of documents, each document named by an opaque id, served
 * through the content URIs DocumentsContract builds. The dispatch here is the platform's:
 * query() routes by URI shape to queryRoots/queryDocument/queryChildDocuments (and the
 * recent/search variants), openFile() to openDocument(), and call() carries the document
 * operations (create, delete, rename, copy, move, remove) DocumentsContract drives. */
public abstract class DocumentsProvider extends ContentProvider {
    public static final String[] DEFAULT_ROOT_PROJECTION = new String[] {
        DocumentsContract.Root.COLUMN_ROOT_ID, DocumentsContract.Root.COLUMN_MIME_TYPES,
        DocumentsContract.Root.COLUMN_FLAGS, DocumentsContract.Root.COLUMN_ICON,
        DocumentsContract.Root.COLUMN_TITLE, DocumentsContract.Root.COLUMN_SUMMARY,
        DocumentsContract.Root.COLUMN_DOCUMENT_ID, DocumentsContract.Root.COLUMN_AVAILABLE_BYTES,
    };
    public static final String[] DEFAULT_DOCUMENT_PROJECTION = new String[] {
        DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_MIME_TYPE,
        DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_LAST_MODIFIED,
        DocumentsContract.Document.COLUMN_FLAGS, DocumentsContract.Document.COLUMN_SIZE,
    };

    public DocumentsProvider() {}

    @Override public boolean onCreate() { return true; }

    public abstract Cursor queryRoots(String[] projection) throws FileNotFoundException;
    public Cursor queryRoot(String rootId, String[] projection) throws FileNotFoundException {
        Cursor c = queryRoots(projection);
        if (c == null) return null;
        int col = c.getColumnIndex(DocumentsContract.Root.COLUMN_ROOT_ID);
        if (col < 0) return c;
        String[] cols = c.getColumnNames();
        android.database.MatrixCursor out = new android.database.MatrixCursor(cols);
        while (c.moveToNext()) {
            if (!rootId.equals(c.getString(col))) continue;
            Object[] row = new Object[cols.length];
            for (int i = 0; i < cols.length; i++) {
                switch (c.getType(i)) {
                case Cursor.FIELD_TYPE_INTEGER: row[i] = c.getLong(i); break;
                case Cursor.FIELD_TYPE_FLOAT: row[i] = c.getDouble(i); break;
                case Cursor.FIELD_TYPE_BLOB: row[i] = c.getBlob(i); break;
                case Cursor.FIELD_TYPE_NULL: row[i] = null; break;
                default: row[i] = c.getString(i); break;
                }
            }
            out.addRow(row);
        }
        c.close();
        return out;
    }
    public abstract Cursor queryDocument(String documentId, String[] projection) throws FileNotFoundException;
    public abstract Cursor queryChildDocuments(String parentDocumentId, String[] projection, String sortOrder) throws FileNotFoundException;
    public Cursor queryChildDocuments(String parentDocumentId, String[] projection, Bundle queryArgs, CancellationSignal signal) throws FileNotFoundException {
        return queryChildDocuments(parentDocumentId, projection, (String) null);
    }
    public Cursor querySearchDocuments(String rootId, String query, String[] projection) throws FileNotFoundException {
        return new android.database.MatrixCursor(projection != null ? projection : DEFAULT_DOCUMENT_PROJECTION);
    }
    public Cursor queryRecentDocuments(String rootId, String[] projection) throws FileNotFoundException {
        return new android.database.MatrixCursor(projection != null ? projection : DEFAULT_DOCUMENT_PROJECTION);
    }
    public abstract ParcelFileDescriptor openDocument(String documentId, String mode, CancellationSignal signal) throws FileNotFoundException;
    public android.content.res.AssetFileDescriptor openDocumentThumbnail(String documentId, android.graphics.Point sizeHint, CancellationSignal signal) throws FileNotFoundException {
        throw new FileNotFoundException("No thumbnail for " + documentId);
    }
    public String createDocument(String parentDocumentId, String mimeType, String displayName) throws FileNotFoundException {
        throw new UnsupportedOperationException("Create not supported");
    }
    public void deleteDocument(String documentId) throws FileNotFoundException {
        throw new UnsupportedOperationException("Delete not supported");
    }
    public String renameDocument(String documentId, String displayName) throws FileNotFoundException {
        throw new UnsupportedOperationException("Rename not supported");
    }
    public String copyDocument(String sourceDocumentId, String targetParentDocumentId) throws FileNotFoundException {
        throw new UnsupportedOperationException("Copy not supported");
    }
    public String moveDocument(String sourceDocumentId, String sourceParentDocumentId, String targetParentDocumentId) throws FileNotFoundException {
        throw new UnsupportedOperationException("Move not supported");
    }
    public void removeDocument(String documentId, String parentDocumentId) throws FileNotFoundException {
        deleteDocument(documentId);
    }
    public boolean isChildDocument(String parentDocumentId, String documentId) { return false; }
    public DocumentsContract.Path findDocumentPath(String parentDocumentId, String childDocumentId) throws FileNotFoundException {
        java.util.ArrayList<String> path = new java.util.ArrayList<>();
        if (parentDocumentId != null) path.add(parentDocumentId);
        path.add(childDocumentId);
        return new DocumentsContract.Path(null, path);
    }
    public Bundle getDocumentMetadata(String documentId) throws FileNotFoundException { return null; }
    public android.content.IntentSender createWebLinkIntent(String documentId, Bundle options) throws FileNotFoundException { return null; }
    public void ejectRoot(String rootId) {}
    public String trashDocument(String documentId) throws FileNotFoundException { throw new UnsupportedOperationException("Trash not supported"); }
    public String restoreDocumentFromTrash(String documentId, String parentDocumentId) throws FileNotFoundException { throw new UnsupportedOperationException("Trash not supported"); }

    /* URI shapes: root, root/<id>[/recent|/search], document/<id>[/children],
       tree/<treeId>/document/<id>[/children] (the tree prefix names the grant, the
       document is what is asked for). */
    private static List<String> docSegments(Uri uri) {
        List<String> s = uri.getPathSegments();
        if (s.size() >= 2 && "tree".equals(s.get(0))) return s.subList(2, s.size());
        return s;
    }
    private static boolean isChildren(Uri uri) {
        List<String> s = docSegments(uri);
        return s.size() == 3 && "document".equals(s.get(0)) && "children".equals(s.get(2));
    }
    private static String docIdOf(Uri uri) {
        List<String> s = docSegments(uri);
        return s.size() >= 2 && "document".equals(s.get(0)) ? s.get(1) : null;
    }

    @Override public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        try { return queryDocuments(uri, projection, null, sortOrder); }
        catch (FileNotFoundException e) { return null; }
    }
    @Override public Cursor query(Uri uri, String[] projection, Bundle queryArgs, CancellationSignal signal) {
        try { return queryDocuments(uri, projection, queryArgs, null); }
        catch (FileNotFoundException e) { return null; }
    }
    private Cursor queryDocuments(Uri uri, String[] projection, Bundle queryArgs, String sortOrder) throws FileNotFoundException {
        List<String> s = docSegments(uri);
        if (s.size() == 1 && "root".equals(s.get(0))) return queryRoots(projection);
        if (s.size() >= 2 && "root".equals(s.get(0))) {
            if (s.size() == 3 && "recent".equals(s.get(2))) return queryRecentDocuments(s.get(1), projection);
            if (s.size() == 3 && "search".equals(s.get(2))) return querySearchDocuments(s.get(1), uri.getQueryParameter("query"), projection);
            return queryRoot(s.get(1), projection);
        }
        String docId = docIdOf(uri);
        if (docId != null) {
            if (isChildren(uri)) return queryArgs != null ? queryChildDocuments(docId, projection, queryArgs, null) : queryChildDocuments(docId, projection, sortOrder);
            return queryDocument(docId, projection);
        }
        return null;
    }
    @Override public String getType(Uri uri) {
        List<String> s = docSegments(uri);
        if (s.size() >= 1 && "root".equals(s.get(0))) return DocumentsContract.Root.MIME_TYPE_ITEM;
        if (isChildren(uri)) return android.content.ContentResolver.CURSOR_DIR_BASE_TYPE + "/vnd.android.document";
        String docId = docIdOf(uri);
        if (docId != null) {
            try (Cursor c = queryDocument(docId, new String[] { DocumentsContract.Document.COLUMN_MIME_TYPE })) {
                if (c != null && c.moveToFirst()) return c.getString(0);
            } catch (Exception e) {}
        }
        return null;
    }
    @Override public Uri insert(Uri uri, ContentValues values) { throw new UnsupportedOperationException("Insert not supported"); }
    @Override public int delete(Uri uri, String selection, String[] selectionArgs) { throw new UnsupportedOperationException("Delete not supported"); }
    @Override public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) { throw new UnsupportedOperationException("Update not supported"); }
    @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        String docId = docIdOf(uri);
        if (docId == null) throw new FileNotFoundException("Not a document: " + uri);
        return openDocument(docId, mode, null);
    }
    @Override public android.content.res.AssetFileDescriptor openTypedAssetFile(Uri uri, String mimeType, Bundle opts, CancellationSignal signal) throws FileNotFoundException {
        String docId = docIdOf(uri);
        if (docId != null && mimeType != null && mimeType.startsWith("image/")) {
            try {
                android.graphics.Point size = null;
                Object sizeObj = opts != null ? opts.get(android.content.ContentResolver.EXTRA_SIZE) : null;
                if (sizeObj instanceof android.graphics.Point) size = (android.graphics.Point) sizeObj;
                return openDocumentThumbnail(docId, size, signal);
            } catch (FileNotFoundException e) { /* fall through to the document itself */ }
        }
        return openAssetFile(uri, "r");
    }
    private String docIdFromExtras(Bundle extras, String key) {
        if (extras == null) return null;
        Uri u = extras.getParcelable(key);
        return u != null ? docIdOf(u) : null;
    }
    private Bundle uriResult(String documentId) {
        Bundle out = new Bundle();
        if (documentId != null) out.putParcelable(DocumentsContract.EXTRA_URI, DocumentsContract.buildDocumentUri(getAuthority(), documentId));
        return out;
    }
    private Bundle boolResult(boolean v) {
        Bundle out = new Bundle();
        out.putBoolean(DocumentsContract.EXTRA_RESULT, v);
        return out;
    }
    @Override public Bundle call(String method, String arg, Bundle extras) {
        try {
            switch (method) {
            case DocumentsContract.METHOD_CREATE_DOCUMENT: {
                String parent = docIdFromExtras(extras, DocumentsContract.EXTRA_URI);
                String mime = extras != null ? extras.getString(DocumentsContract.Document.COLUMN_MIME_TYPE) : null;
                String name = extras != null ? extras.getString(DocumentsContract.Document.COLUMN_DISPLAY_NAME) : null;
                return uriResult(createDocument(parent, mime, name));
            }
            case DocumentsContract.METHOD_DELETE_DOCUMENT:
                deleteDocument(docIdFromExtras(extras, DocumentsContract.EXTRA_URI));
                return boolResult(true);
            case DocumentsContract.METHOD_RENAME_DOCUMENT: {
                String docId = docIdFromExtras(extras, DocumentsContract.EXTRA_URI);
                String name = extras != null ? extras.getString(DocumentsContract.Document.COLUMN_DISPLAY_NAME) : null;
                return uriResult(renameDocument(docId, name));
            }
            case DocumentsContract.METHOD_COPY_DOCUMENT: {
                String src = docIdFromExtras(extras, DocumentsContract.EXTRA_URI);
                String target = docIdFromExtras(extras, DocumentsContract.EXTRA_PARENT_URI);
                return uriResult(copyDocument(src, target));
            }
            case DocumentsContract.METHOD_MOVE_DOCUMENT: {
                String src = docIdFromExtras(extras, DocumentsContract.EXTRA_URI);
                String srcParent = docIdFromExtras(extras, DocumentsContract.EXTRA_PARENT_URI);
                String target = docIdFromExtras(extras, DocumentsContract.EXTRA_TARGET_URI);
                return uriResult(moveDocument(src, srcParent, target));
            }
            case DocumentsContract.METHOD_REMOVE_DOCUMENT: {
                String docId = docIdFromExtras(extras, DocumentsContract.EXTRA_URI);
                String parent = docIdFromExtras(extras, DocumentsContract.EXTRA_PARENT_URI);
                removeDocument(docId, parent);
                return boolResult(true);
            }
            case DocumentsContract.METHOD_IS_CHILD_DOCUMENT: {
                String parent = docIdFromExtras(extras, DocumentsContract.EXTRA_URI);
                String child = docIdFromExtras(extras, DocumentsContract.EXTRA_TARGET_URI);
                return boolResult(parent != null && child != null && isChildDocument(parent, child));
            }
            case DocumentsContract.METHOD_FIND_DOCUMENT_PATH: {
                String docId = docIdFromExtras(extras, DocumentsContract.EXTRA_URI);
                String parent = docIdFromExtras(extras, DocumentsContract.EXTRA_PARENT_URI);
                Bundle out = new Bundle();
                out.putParcelable(DocumentsContract.EXTRA_RESULT, findDocumentPath(parent, docId));
                return out;
            }
            case DocumentsContract.METHOD_GET_DOCUMENT_METADATA:
                return getDocumentMetadata(docIdFromExtras(extras, DocumentsContract.EXTRA_URI));
            case DocumentsContract.METHOD_CREATE_WEB_LINK_INTENT: {
                Bundle out = new Bundle();
                android.content.IntentSender sender = createWebLinkIntent(docIdFromExtras(extras, DocumentsContract.EXTRA_URI),
                    extras != null ? extras.getBundle(DocumentsContract.EXTRA_OPTIONS) : null);
                if (sender != null) out.putParcelable(DocumentsContract.EXTRA_RESULT, sender);
                return out;
            }
            case DocumentsContract.METHOD_EJECT_ROOT: {
                Uri u = extras != null ? extras.getParcelable(DocumentsContract.EXTRA_URI) : null;
                if (u != null) { List<String> s = u.getPathSegments(); if (s.size() >= 2) ejectRoot(s.get(1)); }
                return boolResult(true);
            }
            case DocumentsContract.METHOD_TRASH_DOCUMENT:
                return uriResult(trashDocument(docIdFromExtras(extras, DocumentsContract.EXTRA_URI)));
            case DocumentsContract.METHOD_RESTORE_DOCUMENT_FROM_TRASH: {
                String docId = docIdFromExtras(extras, DocumentsContract.EXTRA_URI);
                String parent = docIdFromExtras(extras, DocumentsContract.EXTRA_PARENT_URI);
                return uriResult(restoreDocumentFromTrash(docId, parent));
            }
            default: return null;
            }
        } catch (FileNotFoundException | UnsupportedOperationException e) {
            Bundle out = new Bundle();
            out.putString(DocumentsContract.EXTRA_ERROR, String.valueOf(e.getMessage()));
            return out;
        }
    }
}
