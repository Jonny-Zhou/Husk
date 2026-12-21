package android.content;
/** Hidden content-provider binder interface; present so reflective probes resolve. */
public interface IContentProvider extends android.os.IInterface {
    default android.os.Bundle call(String callingPkg, String method, String arg, android.os.Bundle extras) { return null; }
    default android.os.Bundle call(String callingPkg, String attributionTag, String method, String arg, android.os.Bundle extras) { return null; }
}
