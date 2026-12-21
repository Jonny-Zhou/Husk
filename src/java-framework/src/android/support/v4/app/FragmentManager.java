package android.support.v4.app;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import java.util.ArrayList;
import java.util.List;

/** Support FragmentManager/Transaction over the activity's content view: add/replace
 *  inflate the fragment's view into the container and run its lifecycle, which covers
 *  the simple single-fragment hosts SDKs use. */
public class FragmentManager {
    final FragmentActivity mActivity;
    final List<Fragment> mFragments = new ArrayList<>();

    FragmentManager(FragmentActivity a) { mActivity = a; }

    public FragmentTransaction beginTransaction() { return new FragmentTransaction(this); }
    public Fragment findFragmentById(int id) {
        for (Fragment f : mFragments) if (f.getId() == id) return f;
        return null;
    }
    public Fragment findFragmentByTag(String tag) {
        for (Fragment f : mFragments) if (tag != null && tag.equals(f.getTag())) return f;
        return null;
    }
    public List<Fragment> getFragments() { return new ArrayList<>(mFragments); }
    public void executePendingTransactions() {}

    public static abstract class FragmentLifecycleCallbacks {
        public void onFragmentPreAttached(FragmentManager fm, Fragment f, android.content.Context context) {}
        public void onFragmentAttached(FragmentManager fm, Fragment f, android.content.Context context) {}
        public void onFragmentViewDestroyed(FragmentManager fm, Fragment f) {}
        public void onFragmentCreated(FragmentManager fm, Fragment f, android.os.Bundle savedInstanceState) {}
        public void onFragmentViewCreated(FragmentManager fm, Fragment f, android.view.View v, android.os.Bundle savedInstanceState) {}
        public void onFragmentStarted(FragmentManager fm, Fragment f) {}
        public void onFragmentResumed(FragmentManager fm, Fragment f) {}
        public void onFragmentPaused(FragmentManager fm, Fragment f) {}
        public void onFragmentStopped(FragmentManager fm, Fragment f) {}
        public void onFragmentDestroyed(FragmentManager fm, Fragment f) {}
    }

    private final java.util.List<FragmentLifecycleCallbacks> mCallbacks = new java.util.ArrayList<>();
    public void registerFragmentLifecycleCallbacks(FragmentLifecycleCallbacks cb, boolean recursive) { if (cb != null) mCallbacks.add(cb); }
    public void unregisterFragmentLifecycleCallbacks(FragmentLifecycleCallbacks cb) { mCallbacks.remove(cb); }
    public boolean popBackStackImmediate() { return false; }
    public void popBackStack() {}
    public int getBackStackEntryCount() { return 0; }

    void huskAdd(int containerId, Fragment f, String tag, boolean replace) {
        ViewGroup container = mActivity != null ? mActivity.findViewById(containerId) : null;
        if (container == null) return;
        if (replace) {
            List<Fragment> old = new ArrayList<>();
            for (Fragment x : mFragments) if (x.getId() == containerId) old.add(x);
            for (Fragment x : old) huskRemove(x);
        }
        f.huskAttach(mActivity, containerId, tag, null);
        f.onAttach(mActivity);
        f.onCreate(null);
        View v = f.onCreateView(LayoutInflater.from(mActivity), container, null);
        if (v == null) v = new FrameLayout(mActivity);
        f.huskAttach(mActivity, containerId, tag, v);
        container.addView(v);
        mFragments.add(f);
        f.onViewCreated(v, null);
        f.onActivityCreated(null);
        f.onStart();
        f.onResume();
    }
    void huskRemove(Fragment f) {
        f.onPause(); f.onStop(); f.onDestroyView();
        View v = f.getView();
        if (v != null && v.getParent() instanceof ViewGroup) ((ViewGroup) v.getParent()).removeView(v);
        f.onDestroy(); f.onDetach();
        f.huskAttach(null, f.getId(), f.getTag(), null);
        mFragments.remove(f);
    }
}
