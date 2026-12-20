package android.content.res;
/** The resources implementation handle AOSP's Resources delegates to.
 *  Loader shells (Virbox) swap mAssets through this object during
 *  attach (1.0.32): the field must exist and getAssets must answer
 *  the swapped manager, or the shell's resources exchange throws
 *  and the real Application never initialises. */
public class ResourcesImpl {
    final AssetManager mAssets;
    public ResourcesImpl() { this(new AssetManager()); }
    public ResourcesImpl(AssetManager assets) { mAssets = assets; }
    public AssetManager getAssets() { return mAssets; }
}
