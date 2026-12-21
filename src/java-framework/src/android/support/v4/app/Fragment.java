package android.support.v4.app;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

/** The support library's Fragment surface (linkage shim; apps driving support fragments
 *  for real UI bundle the support library itself). */
public class Fragment {
    private Bundle mArguments;
    private FragmentActivity mActivity;
    private View mView;
    private int mId;
    private String mTag;

    public Fragment() {}
    public void setArguments(Bundle args) { mArguments = args; }
    public Bundle getArguments() { return mArguments; }
    public FragmentActivity getActivity() { return mActivity; }
    public android.content.Context getContext() { return mActivity; }
    public View getView() { return mView; }
    public int getId() { return mId; }
    public String getTag() { return mTag; }
    public boolean isAdded() { return mActivity != null; }
    public boolean isVisible() { return mView != null && mView.getVisibility() == View.VISIBLE; }
    public boolean isResumed() { return isAdded(); }
    public boolean isDetached() { return false; }
    public boolean isHidden() { return false; }
    public FragmentManager getFragmentManager() { return mActivity != null ? mActivity.getSupportFragmentManager() : null; }
    public FragmentManager getChildFragmentManager() { return getFragmentManager(); }
    public android.content.res.Resources getResources() { return mActivity != null ? mActivity.getResources() : null; }
    public String getString(int resId) { return getResources().getString(resId); }

    public void onAttach(android.content.Context context) {}
    public void onCreate(Bundle savedInstanceState) {}
    public View onCreateView(LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState) { return null; }
    public void onViewCreated(View view, Bundle savedInstanceState) {}
    public void onActivityCreated(Bundle savedInstanceState) {}
    public void onStart() {}
    public void onResume() {}
    public void onHiddenChanged(boolean hidden) {}
    public void onLowMemory() {}
    public void onPause() {}
    public void onStop() {}
    public void onDestroyView() {}
    public void onDestroy() {}
    public void onDetach() {}
    public void onSaveInstanceState(Bundle outState) {}
    public void onActivityResult(int requestCode, int resultCode, android.content.Intent data) {}
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {}
    public void startActivity(android.content.Intent intent) { if (mActivity != null) mActivity.startActivity(intent); }
    public void startActivityForResult(android.content.Intent intent, int requestCode) { if (mActivity != null) mActivity.startActivityForResult(intent, requestCode); }
    public void requestPermissions(String[] permissions, int requestCode) { if (mActivity != null) mActivity.requestPermissions(permissions, requestCode); }
    public void setRetainInstance(boolean retain) {}
    public boolean getRetainInstance() { return false; }
    public void setMenuVisibility(boolean menuVisible) {}
    public void setUserVisibleHint(boolean isVisibleToUser) {}
    public boolean getUserVisibleHint() { return true; }

    void huskAttach(FragmentActivity a, int id, String tag, View v) { mActivity = a; mId = id; mTag = tag; mView = v; }
}
