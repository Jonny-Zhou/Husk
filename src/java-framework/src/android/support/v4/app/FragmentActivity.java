package android.support.v4.app;

/** The support library's FragmentActivity: an Activity hosting a support FragmentManager. */
public class FragmentActivity extends android.app.Activity {
    private FragmentManager mSupportFragmentManager;

    public FragmentManager getSupportFragmentManager() {
        if (mSupportFragmentManager == null) mSupportFragmentManager = new FragmentManager(this);
        return mSupportFragmentManager;
    }
    public android.app.LoaderManager getSupportLoaderManager() { return getLoaderManager(); }
    @Override protected void onDestroy() {
        if (mSupportFragmentManager != null)
            for (Fragment f : mSupportFragmentManager.getFragments()) mSupportFragmentManager.huskRemove(f);
        super.onDestroy();
    }
}
