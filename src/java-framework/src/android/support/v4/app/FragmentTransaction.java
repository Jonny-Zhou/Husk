package android.support.v4.app;

/** Support FragmentTransaction: records operations and applies them on commit. */
public class FragmentTransaction {
    private final FragmentManager mManager;
    private final java.util.List<Runnable> mOps = new java.util.ArrayList<>();

    FragmentTransaction(FragmentManager m) { mManager = m; }

    public FragmentTransaction add(int containerViewId, Fragment fragment) { return add(containerViewId, fragment, null); }
    public FragmentTransaction add(int containerViewId, Fragment fragment, String tag) {
        mOps.add(() -> mManager.huskAdd(containerViewId, fragment, tag, false));
        return this;
    }
    public FragmentTransaction replace(int containerViewId, Fragment fragment) { return replace(containerViewId, fragment, null); }
    public FragmentTransaction replace(int containerViewId, Fragment fragment, String tag) {
        mOps.add(() -> mManager.huskAdd(containerViewId, fragment, tag, true));
        return this;
    }
    public FragmentTransaction remove(Fragment fragment) { mOps.add(() -> mManager.huskRemove(fragment)); return this; }
    public FragmentTransaction hide(Fragment fragment) { mOps.add(() -> { if (fragment.getView() != null) fragment.getView().setVisibility(android.view.View.GONE); }); return this; }
    public FragmentTransaction show(Fragment fragment) { mOps.add(() -> { if (fragment.getView() != null) fragment.getView().setVisibility(android.view.View.VISIBLE); }); return this; }
    public FragmentTransaction detach(Fragment fragment) { return hide(fragment); }
    public FragmentTransaction attach(Fragment fragment) { return show(fragment); }
    public FragmentTransaction addToBackStack(String name) { return this; }
    public FragmentTransaction setTransition(int transition) { return this; }
    public FragmentTransaction setCustomAnimations(int enter, int exit) { return this; }
    public FragmentTransaction setCustomAnimations(int enter, int exit, int popEnter, int popExit) { return this; }
    public FragmentTransaction setReorderingAllowed(boolean allowed) { return this; }
    public FragmentTransaction disallowAddToBackStack() { return this; }
    public boolean isAddToBackStackAllowed() { return true; }
    public boolean isEmpty() { return mOps.isEmpty(); }
    public int commit() { return commitNow(); }
    public int commitAllowingStateLoss() { return commitNow(); }
    public int commitNow() { for (Runnable r : mOps) r.run(); mOps.clear(); return 0; }
    public void commitNowAllowingStateLoss() { commitNow(); }
}
