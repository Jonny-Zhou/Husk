package husk;

import android.graphics.*;
import android.os.Handler;
import android.os.Looper;
import android.view.*;
import java.util.ArrayList;

/**
 * A window's root, as ViewRootImpl: it lays out its view tree to the window's size, and with the other windows draws it into the
 * screen's one bitmap, which the render thread puts over the app's GL (husk.Gfx.present). Touches go to the topmost window that takes
 * them, keys to the topmost focusable one. Everything here runs on the main thread.
 */
public final class ViewRoot implements ViewParent {
    private static final ArrayList<ViewRoot> sRoots = new ArrayList<>();
    private static Bitmap sScreen;
    private static Canvas sCanvas;
    private static boolean sScheduled, sPresentedAny;
    private static Handler sMain;
    private static int sNextViewId = 0x00100000;
    private static int[] sInsets = { 0, 0, 0, 0 };     /* left, top, right, bottom: the notch / status bar and home indicator areas */
    private static int sImeBottom;
    private static ViewRoot sTouchTarget;
    private static boolean sGestureActive;

    final View mView;
    WindowManager.LayoutParams mLp;
    private int mX, mY, mW, mH;
    private boolean mDumpTimer;
    private boolean mLayoutRequested = true, mFirst = true, mRemoved, mHasFocus = true, mInLayout, mInsetsDirty = true;
    private View mFocused;
    private final ViewTreeObserver mObserver = new ViewTreeObserver();
    private final android.os.IBinder mToken = new android.os.Binder();
    private WindowInsets mWindowInsets;
    private int mSystemUi;
    private final KeyEvent.DispatcherState mKeyState = new KeyEvent.DispatcherState();
    private WindowInsetsController mInsetsController;

    private ViewRoot(View v, WindowManager.LayoutParams lp) { mView = v; mLp = new WindowManager.LayoutParams(); mLp.copyFrom(lp); }

    public static Handler mainHandler() { if (sMain == null) sMain = new Handler(Looper.getMainLooper()); return sMain; }
    public static synchronized int nextViewId() { return sNextViewId++; }
    public static ViewRoot of(View v) { for (ViewRoot r : sRoots) if (r.mView == v) return r; return null; }
    public static ArrayList<ViewRoot> roots() { return sRoots; }
    public View getView() { return mView; }

    /** A new window on top of the others. */
    public static ViewRoot add(View v, WindowManager.LayoutParams lp) {
        ViewRoot r = new ViewRoot(v, lp);
        // An activity's own window goes under the windows it already opened (a dialog shown from onCreate is added before the
        // activity's window, which comes after onResume): on Android a dialog stays above the activity it belongs to.
        int at = sRoots.size();
        android.app.Activity owner = lp != null && lp.type == WindowManager.LayoutParams.TYPE_BASE_APPLICATION ? activityOf(v.getContext()) : null;
        if (owner != null) for (int i = 0; i < sRoots.size(); i++) if (activityOf(sRoots.get(i).mView.getContext()) == owner) { at = i; break; }
        boolean under = at < sRoots.size();
        sRoots.add(at, r);
        if (under) for (int i = at + 1; i < sRoots.size(); i++) if (sRoots.get(i).focusable()) { r.mHasFocus = false; break; }
        if (v.getLayoutParams() == null) v.setLayoutParams(r.mLp);
        r.attach();
        android.webkit.WebView.huskWindowsChanged();
        if (r.mHasFocus) for (ViewRoot o : sRoots) if (o != r && o.mHasFocus && r.focusable()) { o.mHasFocus = false; o.mView.dispatchWindowFocusChanged(false); o.mObserver.huskWindowFocus(false); }
        scheduleFrame();
        return r;
    }
    private WindowInsets computeInsets() {
        boolean full = mLp.type == WindowManager.LayoutParams.TYPE_BASE_APPLICATION || mLp.type == WindowManager.LayoutParams.TYPE_APPLICATION;
        if (!full) return WindowInsets.huskOf(0, 0, 0, 0, Math.max(0, sImeBottom - (screenH() - mY - mH)), null);
        /* Per-bar, as Android: hiding the status bar alone zeroes the top
           inset (content expands under it) and hiding the navigation bar
           alone zeroes the bottom. The old both-bars rule left the top
           inset standing for FLAG_FULLSCREEN-only apps, so hidden-status
           content never spread and the status strip showed through. */
        boolean statusHidden = statusBarHidden(), navHidden = navBarHidden();
        if (!statusHidden && !navHidden) {
            // bars showing: the top is the status bar, the bottom the home indicator, the sides only the notch and the screen's
            // corners -- a cutout, which a window that lays out into it (short edges, always) covers. A fullscreen window (no status
            // bar) is a game's: on iOS it draws under the home indicator too, so it gets the whole screen from the first layout
            // (games that size themselves once, as PvZ does, otherwise keep the smaller size after hiding the bars)
            WindowManager.LayoutParams wa = windowAttrs();
            int mode = wa.layoutInDisplayCutoutMode;
            boolean into = mode == WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES || mode == WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
            boolean fs = (wa.flags & WindowManager.LayoutParams.FLAG_FULLSCREEN) != 0;
            if (!into && !fs) return screenInsets();
            return WindowInsets.huskOf(into ? 0 : sInsets[0], sInsets[1], into ? 0 : sInsets[2], fs ? 0 : sInsets[3], sImeBottom, cutout(),
                    true, true, android.graphics.Insets.of(sInsets[0], sInsets[1], sInsets[2], sInsets[3]));
        }
        // a bar hidden: its inset goes; what is left is the cutout, unless the window lays out into it (short edges, always),
        // in which case the app gets the whole screen and keeps its UI clear of the notch itself (getDisplayCutout)
        DisplayCutout c = cutout();
        int mode = windowAttrs().layoutInDisplayCutoutMode;
        boolean into = mode == WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES || mode == WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        int left = into ? 0 : sInsets[0], right = into ? 0 : sInsets[2];
        int top = statusHidden ? (into ? 0 : (c != null ? c.getSafeInsetTop() : 0)) : sInsets[1];
        int bottom = navHidden ? 0 : sInsets[3];
        if (statusHidden && navHidden && !into && c != null) { left = c.getSafeInsetLeft(); right = c.getSafeInsetRight(); }
        return WindowInsets.huskOf(left, top, right, bottom, sImeBottom, c,
                !statusHidden, !navHidden, android.graphics.Insets.of(sInsets[0], sInsets[1], sInsets[2], sInsets[3]));
    }
    /** The window's attributes as the app last set them (an activity may change getWindow().getAttributes() in place). */
    private WindowManager.LayoutParams windowAttrs() {
        if (mView instanceof DecorView) return ((DecorView) mView).getWindowHusk().getAttributes();
        return mLp;
    }
    /** The app hid the status and navigation bars (WindowInsetsController.hide, or the old immersive flags). */
    private boolean barsHidden() { return statusBarHidden() && navBarHidden(); }
    /** The focused window's runtime bar state (WindowInsetsController.hide/show), for the host's bar report:
     *  the declarative report (Window.huskReportBarColors) reads window flags only, so a runtime hide --
     *  a video player going fullscreen -- never reached the host's bars (1.0.35). */
    public static boolean huskRuntimeBarHidden(boolean status) {
        for (ViewRoot r : sRoots) if (r.mHasFocus) return status ? r.mStatusHidden : r.mNavHidden;
        return false;
    }
    /** Tell the host the runtime bar state changed: the both-bars channel, and a fresh declarative
     *  report whose visibility now includes the per-bar runtime state. */
    private void reportRuntimeBars() {
        Native.setBarsHidden(barsHidden());
        if (mView instanceof DecorView) ((DecorView) mView).getWindowHusk().huskReportBarColors();
    }
    private boolean statusBarHidden() {
        int ui = mSystemUi | mView.getSystemUiVisibility() | windowAttrs().systemUiVisibility;
        return mStatusHidden || (ui & View.SYSTEM_UI_FLAG_FULLSCREEN) != 0;
    }
    private boolean navBarHidden() {
        int ui = mSystemUi | mView.getSystemUiVisibility() | windowAttrs().systemUiVisibility;
        return mNavHidden || (ui & View.SYSTEM_UI_FLAG_HIDE_NAVIGATION) != 0;
    }
    private boolean mStatusHidden, mNavHidden;
    private int mSysUiTold = -1;
    /** As ViewRootImpl: the window's views hear the bars' visibility when it is first laid out and whenever it changes
     *  (OnSystemUiVisibilityChangeListener; games re-hide the bars from it). */
    private void tellSystemUi() {
        int v = barsHidden() ? View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION : 0;
        if (v == mSysUiTold || mRemoved) return;
        mSysUiTold = v;
        // the host draws its own bars (ZC's nav bar): hiding only the insets
        // never hid those, so fullscreen looked un-fullscreen
        Native.setBarsHidden(barsHidden());
        mainHandler().post(() -> { if (!mRemoved) mView.dispatchSystemUiVisibilityChanged(v); });
    }
    private void attach() {
        // as ViewRootImpl: the window's insets are known by the time its views hear they are attached (getRootWindowInsets)
        if (mWindowInsets == null) mWindowInsets = computeInsets();
        mView.huskAttach(this);
        if (mView instanceof DecorView) ((DecorView) mView).huskReplayPendingInsets();
        mObserver.huskAttached(true);
    }
    public void remove() {
        if (mRemoved) return;
        mRemoved = true;
        boolean hadFocus = mHasFocus;
        sRoots.remove(this);
        if (sTouchTarget == this) sTouchTarget = null;
        mView.huskDetach();
        android.webkit.WebView.huskWindowsChanged();
        mObserver.huskAttached(false);
        if (hadFocus) {
            for (int i = sRoots.size() - 1; i >= 0; i--) {
                ViewRoot o = sRoots.get(i);
                if (o.focusable()) { if (!o.mHasFocus) { o.mHasFocus = true; o.mView.dispatchWindowFocusChanged(true); o.mObserver.huskWindowFocus(true); } break; }
            }
        }
        scheduleFrame();
    }
    public void setLayoutParams(WindowManager.LayoutParams lp) { mLp.copyFrom(lp); mView.setLayoutParams(mLp); mLayoutRequested = true; scheduleFrame(); }
    public WindowManager.LayoutParams layoutParams() { return mLp; }
    private boolean focusable() { return (mLp.flags & WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) == 0; }

    // ---- what views ask of their root
    public ViewTreeObserver observer() { return mObserver; }
    public Handler handler() { return mainHandler(); }
    public android.os.IBinder token() { return mToken; }
    public View focused() { return mFocused; }
    public void setFocused(View v) {
        View old = mFocused;
        mFocused = v;
        if (old != v) InputMethods.focusChanged(old, v);
    }
    public boolean hasWindowFocus() { return mHasFocus; }
    public boolean isInLayout() { return mInLayout; }
    public int width() { return mW; }
    public int height() { return mH; }
    public int windowX() { return mX; }
    public int windowY() { return mY; }
    public KeyEvent.DispatcherState keyDispatcherState() { return mKeyState; }
    public void keepScreenOn(boolean on) {}
    public void invalidate() { scheduleFrame(); }
    public void invalidateFromAnyThread() { if (Looper.myLooper() == Looper.getMainLooper()) scheduleFrame(); else mainHandler().post(ViewRoot::scheduleFrame); }
    public void requestLayout() { mLayoutRequested = true; scheduleFrame(); }
    public void requestApplyInsets() { mInsetsDirty = true; mLayoutRequested = true; scheduleFrame(); }
    public WindowInsets insets() { return mWindowInsets; }
    public int systemUi() { return mSystemUi; }
    public void systemUiChanged(int v) { mSystemUi = v; requestApplyInsets(); if (mSysUiTold >= 0) tellSystemUi(); }
    public void visibleDisplayFrame(Rect r) { r.set(sInsets[0], sInsets[1], screenW() - sInsets[2], screenH() - Math.max(sInsets[3], sImeBottom)); }
    public WindowInsetsController insetsController() {
        if (mInsetsController == null) mInsetsController = new WindowInsetsController() {
            int appearance, behavior;
            public void show(int types) {
                if ((types & WindowInsets.Type.ime()) != 0 && mFocused != null) InputMethods.show(mFocused);
                boolean changed = false;
                if ((types & WindowInsets.Type.statusBars()) != 0 && mStatusHidden) { mStatusHidden = false; changed = true; }
                if ((types & WindowInsets.Type.navigationBars()) != 0 && mNavHidden) { mNavHidden = false; changed = true; }
                if (changed) { requestApplyInsets(); reportRuntimeBars(); }
            }
            public void hide(int types) {
                if ((types & WindowInsets.Type.ime()) != 0) InputMethods.hide();
                boolean changed = false;
                if ((types & WindowInsets.Type.statusBars()) != 0 && !mStatusHidden) { mStatusHidden = true; changed = true; }
                if ((types & WindowInsets.Type.navigationBars()) != 0 && !mNavHidden) { mNavHidden = true; changed = true; }
                if (changed) { requestApplyInsets(); reportRuntimeBars(); }
            }
            public void setSystemBarsAppearance(int a, int mask) { appearance = (appearance & ~mask) | (a & mask); }
            public int getSystemBarsAppearance() { return appearance; }
            public void setSystemBarsBehavior(int b) { behavior = b; }
            public int getSystemBarsBehavior() { return behavior; }
        };
        return mInsetsController;
    }

    // ---- insets from the host
    /** The screen's insets in pixels (Husk's host tells them), and the keyboard's height. */
    public static void setInsets(int l, int t, int r, int b) { sInsets = new int[] { l, t, r, b }; for (ViewRoot v : sRoots) v.requestApplyInsets(); }
    public static void setImeHeight(int h) { if (h != sImeBottom) { sImeBottom = h; for (ViewRoot v : sRoots) v.requestApplyInsets(); } }
    public static int imeHeight() { return sImeBottom; }
    public static int[] screenInsetsHusk() { return sInsets; }
    public static WindowInsets screenInsets() { return WindowInsets.huskOf(sInsets[0], sInsets[1], sInsets[2], sInsets[3], sImeBottom, cutout()); }
    /** The notch and the screen's rounded corners: the host's safe area on the sides and top (the bottom is the home indicator, a bar). */
    public static DisplayCutout cutout() {
        return sInsets[0] > 0 || sInsets[1] > 0 || sInsets[2] > 0 ? new DisplayCutout(new Rect(sInsets[0], sInsets[1], sInsets[2], 0), null) : null;
    }
    static int screenW() { return Native.screenWidth(); }
    static int screenH() { return Native.screenHeight(); }

    // ---- the frame
    public static void scheduleFrame() {
        if (sScheduled) return;
        sScheduled = true;
        Choreographer.getMainThreadInstance().postCallback(Choreographer.CALLBACK_TRAVERSAL, ViewRoot::doFrame, null);
    }
    private static void doFrame() {
        sScheduled = false;
        ArrayList<ViewRoot> roots = new ArrayList<>(sRoots);
        for (ViewRoot r : roots) if (!r.mRemoved) r.performLayout();
        for (ViewRoot r : roots) if (!r.mRemoved && r.mObserver.dispatchOnPreDraw()) { scheduleFrame(); }
        drawAll(roots);
        for (ViewRoot r : roots) if (!r.mRemoved) r.mObserver.dispatchOnDraw();
    }
    private static Boolean sDump;
    private long mLastDump;
    /** TL_VIEW_DUMP: the window's views, with their frames, to the log (every 3 s while it lays out). */
    private static void dump(View v, int depth) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < depth; i++) b.append("  ");
        b.append(v.getClass().getName()).append(' ').append(v.getLeft()).append(',').append(v.getTop()).append(' ').append(v.getWidth()).append('x').append(v.getHeight());
        if (v.getVisibility() != View.VISIBLE) b.append(v.getVisibility() == View.GONE ? " GONE" : " INVISIBLE");
        if (v.getAlpha() != 1f) b.append(" a=").append(v.getAlpha());
        if (v.getLayerType() != View.LAYER_TYPE_NONE) b.append(" layer=").append(v.getLayerType());
        if (v.getId() != View.NO_ID) b.append(" #").append(Integer.toHexString(v.getId()));
        if (v instanceof android.widget.TextView) {
            CharSequence tx = ((android.widget.TextView) v).getText();
            StringBuilder e = new StringBuilder();
            for (int i = 0; tx != null && i < tx.length(); i++) { char ch = tx.charAt(i); if (ch < 32 || ch > 126) e.append(String.format("\\u%04x", (int) ch)); else e.append(ch); }
            b.append(" \"").append(e).append('"');
            if (tx instanceof android.text.Spanned) for (Object sp : ((android.text.Spanned) tx).getSpans(0, tx.length(), Object.class)) {
                b.append(" span=").append(sp.getClass().getName());
                if (sp instanceof android.text.style.DynamicDrawableSpan) { android.graphics.drawable.Drawable dd = ((android.text.style.DynamicDrawableSpan) sp).getDrawable(); b.append('(').append(dd == null ? "null" : dd.getClass().getName() + " " + dd.getBounds() + " cf=" + dd.getColorFilter()).append(')'); }
            }
            android.text.TextPaint tp = ((android.widget.TextView) v).getPaint();
            b.append(" color=").append(Integer.toHexString(tp.getColor())).append(tp.getShader() != null ? " shader=" + tp.getShader().getClass().getSimpleName() : "")
             .append(tp.getXfermode() != null ? " xfer" : "").append(tp.getColorFilter() != null ? " cf" : "").append(tp.getMaskFilter() != null ? " mask" : "");
        }
        android.graphics.drawable.Drawable bg = v.getBackground();
        if (bg instanceof android.graphics.drawable.InsetDrawable && ((android.graphics.drawable.InsetDrawable) bg).getDrawable() != null) {
            b.append(" bg=Inset(");
            bg = ((android.graphics.drawable.InsetDrawable) bg).getDrawable();
        }
        if (bg != null) {
            b.append(" bg=").append(bg.getClass().getSimpleName());
            if (bg instanceof android.graphics.drawable.ColorDrawable) b.append('#').append(Integer.toHexString(((android.graphics.drawable.ColorDrawable) bg).getColor()));
            if (bg instanceof android.graphics.drawable.GradientDrawable && ((android.graphics.drawable.GradientDrawable) bg).getColor() != null) b.append(((android.graphics.drawable.GradientDrawable) bg).getColor());
            b.append(" alpha=").append(bg.getAlpha());
            if (v.getBackgroundTintList() != null) b.append(" tint=").append(v.getBackgroundTintList());
        }
        android.view.ViewGroup.LayoutParams lp = v.getLayoutParams();
        if (lp != null) {
            b.append(" lp=").append(lp.getClass().getSimpleName()).append('(').append(lp.width).append(',').append(lp.height).append(')');
            for (String f : new String[] { "topToTop", "topToBottom", "bottomToBottom", "leftToLeft", "startToStart", "endToEnd", "rightToRight", "horizontalBias", "dimensionRatio" }) {
                try { java.lang.reflect.Field fl = lp.getClass().getField(f); Object o = fl.get(lp); if (o != null && !"-1".equals(String.valueOf(o)) && !"0.5".equals(String.valueOf(o))) b.append(' ').append(f).append('=').append(o); } catch (Exception e) {}
            }
        }
        android.util.Log.d("ViewDump", b.toString());
        if (v instanceof android.view.ViewGroup) { android.view.ViewGroup g = (android.view.ViewGroup) v; for (int i = 0; i < g.getChildCount(); i++) dump(g.getChildAt(i), depth + 1); }
    }
    private int mLastScreenW = -1, mLastScreenH = -1;
    private boolean mLastNight;
    private void performLayout() {
        int sw = screenW(), sh = screenH();
        /* The surface changed size or the phone flipped night mode: refresh the
           resources' configuration and metrics, relayout, and let the app hear it
           (AppRunner recreates an activity that did not declare it handles this). */
        boolean night = Native.nightMode();
        if (mLastScreenW >= 0 && (sw != mLastScreenW || sh != mLastScreenH || night != mLastNight)) {
            int changed = 0;
            if (sw != mLastScreenW || sh != mLastScreenH) {
                changed |= android.content.pm.ActivityInfo.CONFIG_SCREEN_SIZE | android.content.pm.ActivityInfo.CONFIG_SMALLEST_SCREEN_SIZE;
                if ((sw > sh) != (mLastScreenW > mLastScreenH)) changed |= android.content.pm.ActivityInfo.CONFIG_ORIENTATION | android.content.pm.ActivityInfo.CONFIG_SCREEN_LAYOUT;
            }
            if (night != mLastNight) changed |= android.content.pm.ActivityInfo.CONFIG_UI_MODE;
            android.content.res.Configuration cfg = android.content.res.Configuration.huskDevice();
            android.util.DisplayMetrics dm = new android.util.DisplayMetrics();
            dm.setToDefaults();
            float d = Native.density();
            dm.widthPixels = sw; dm.heightPixels = sh; dm.density = d; dm.scaledDensity = d; dm.densityDpi = (int) (d * 160);
            mView.getResources().updateConfiguration(cfg, dm);
            android.content.res.Resources.getSystem().updateConfiguration(cfg, dm);
            mLayoutRequested = true;
            requestApplyInsets();
            /* Rotation re-registers input (1.0.32): the gesture in
               flight was aimed through the old presentation; cancel
               it at its target and forget the pointer table, so the
               first tap after the turn starts a fresh gesture
               through the new transform (touch died after
               landscape -> portrait until reopen). */
            if (sTouchTarget != null) {
                long t = android.os.SystemClock.uptimeMillis();
                MotionEvent c = MotionEvent.huskObtain(t, t, MotionEvent.ACTION_CANCEL, 1,
                        new int[]{0}, new float[]{0}, new float[]{0});
                sTouchTarget.mView.dispatchTouchEvent(c);
                sTouchTarget = null;
            }
            sGestureActive = false;
            AppRunner.resetTouchPointers();
            AppRunner.onConfigurationChanged(cfg, changed);
        }
        mLastScreenW = sw; mLastScreenH = sh; mLastNight = night;
        if (mInsetsDirty || mFirst) {
            mInsetsDirty = false;
            mWindowInsets = computeInsets();
            mView.dispatchApplyWindowInsets(mWindowInsets);
            mLayoutRequested = true;
            if (mSysUiTold >= 0) tellSystemUi();
        }
        if (!mLayoutRequested && !mView.isLayoutRequested()) return;
        mLayoutRequested = false;
        mInLayout = true;
        try {
            int ws, hs;
            int lw = mLp.width, lh = mLp.height;
            int maxW = sw, maxH = sh;
            /* A window that does not fill the screen (a dialog, a popup)
             * is measured against the usable area, not the full surface
             * (1.0.32): measured against the full height, a tall dialog
             * overflowed the area its gravity placed it in and its
             * buttons slid under the navigation bar (Wandoujia). The
             * area is the same one Gravity.apply uses below. */
            boolean fillsScreen = lw == ViewGroup.LayoutParams.MATCH_PARENT && lh == ViewGroup.LayoutParams.MATCH_PARENT;
            if (!fillsScreen && (mLp.type >= 1000 || (mLp.flags & WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS) == 0 && mLp.type != WindowManager.LayoutParams.TYPE_BASE_APPLICATION)) {
                maxW = sw - sInsets[0] - sInsets[2];
                maxH = sh - sInsets[1] - Math.max(sInsets[3], sImeBottom);
            }
            if (lw == ViewGroup.LayoutParams.MATCH_PARENT) ws = View.MeasureSpec.makeMeasureSpec(maxW, View.MeasureSpec.EXACTLY);
            else if (lw == ViewGroup.LayoutParams.WRAP_CONTENT) ws = View.MeasureSpec.makeMeasureSpec(maxW, View.MeasureSpec.AT_MOST);
            else ws = View.MeasureSpec.makeMeasureSpec(lw, View.MeasureSpec.EXACTLY);
            if (lh == ViewGroup.LayoutParams.MATCH_PARENT) hs = View.MeasureSpec.makeMeasureSpec(maxH, View.MeasureSpec.EXACTLY);
            else if (lh == ViewGroup.LayoutParams.WRAP_CONTENT) hs = View.MeasureSpec.makeMeasureSpec(maxH, View.MeasureSpec.AT_MOST);
            else hs = View.MeasureSpec.makeMeasureSpec(lh, View.MeasureSpec.EXACTLY);
            mView.measure(ws, hs);
            int w = mView.getMeasuredWidth(), h = mView.getMeasuredHeight();
            // where the window goes: gravity and offsets for windows that do not fill the screen (dialogs, popups, toasts)
            int g = mLp.gravity;
            Rect out = new Rect();
            if (g == 0 && (lw != ViewGroup.LayoutParams.MATCH_PARENT || lh != ViewGroup.LayoutParams.MATCH_PARENT)) g = Gravity.TOP | Gravity.LEFT;
            if (g == 0) out.set(0, 0, w, h);
            else {
                Rect area = new Rect(0, 0, sw, sh);
                if (mLp.type >= 1000 || (mLp.flags & WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS) == 0 && mLp.type != WindowManager.LayoutParams.TYPE_BASE_APPLICATION)
                    area.set(sInsets[0], sInsets[1], sw - sInsets[2], sh - Math.max(sInsets[3], sImeBottom));
                Gravity.apply(g, w, h, area, mLp.x, mLp.y, out);
                /* Final guard (1.0.32): a window larger than its area
                 * (an explicit size, a stale measure) stays inside the
                 * usable area, so its controls remain reachable. */
                if (out.left < area.left) { out.right -= area.left - out.left; out.left = area.left; }
                if (out.top < area.top) { out.bottom -= area.top - out.top; out.top = area.top; }
                if (out.right > area.right) { out.left -= out.right - area.right; out.right = area.right; if (out.left < area.left) out.left = area.left; }
                if (out.bottom > area.bottom) { out.top -= out.bottom - area.bottom; out.bottom = area.bottom; if (out.top < area.top) out.top = area.top; }
                w = out.width(); h = out.height();
            }
            mX = out.left; mY = out.top; mW = w; mH = h;
            mView.layout(0, 0, w, h);
        } finally { mInLayout = false; }
        mObserver.dispatchOnGlobalLayout();
        if (sDump == null) sDump = System.getenv("TL_VIEW_DUMP") != null;
        if (sDump) {
            long now = android.os.SystemClock.uptimeMillis();
            if (now - mLastDump > 3000) { mLastDump = now; dump(mView, 0); }
            if (!mDumpTimer) {                  /* and again every 4 s, laid out again or not: a window that never relayouts shows why */
                mDumpTimer = true;
                final Runnable[] again = new Runnable[1];
                again[0] = () -> { if (mRemoved) return; android.util.Log.d("ViewDump", "---- " + mView.getClass().getName() + " (timer; layout requested " + mView.isLayoutRequested() + ")"); dump(mView, 0); mainHandler().postDelayed(again[0], 4000); };
                mainHandler().postDelayed(again[0], 4000);
            }
        }
        if (mFirst) {
            mFirst = false;
            tellSystemUi();
            if (mHasFocus) { mView.dispatchWindowFocusChanged(true); mObserver.huskWindowFocus(true); }
            if (mView.findFocus() == null && mView instanceof ViewGroup) { /* the first focusable view takes focus when it asks; nothing forced */ }
        }
    }
    private static void drawAll(ArrayList<ViewRoot> roots) {
        int sw = screenW(), sh = screenH();
        if (sScreen == null || sScreen.getWidth() != sw || sScreen.getHeight() != sh) {
            if (sCanvas != null) sCanvas.huskRelease();
            sScreen = Bitmap.createBitmap(sw, sh, Bitmap.Config.ARGB_8888);
            sCanvas = new Canvas(sScreen);
        }
        sScreen.eraseColor(0);
        int gen = sScreen.getGenerationId();
        Paint dim = null;
        boolean drew = false;
        for (ViewRoot r : roots) {
            if (r.mRemoved || r.mView.getVisibility() != View.VISIBLE) continue;
            if ((r.mLp.flags & WindowManager.LayoutParams.FLAG_DIM_BEHIND) != 0 && r.mLp.dimAmount > 0) {
                if (dim == null) dim = new Paint();
                dim.setColor(Color.argb(Math.round(Math.min(1, r.mLp.dimAmount) * 0.6f * 255), 0, 0, 0));
                sCanvas.drawRect(0, 0, sw, sh, dim);
            }
            int save = sCanvas.save();
            sCanvas.translate(r.mX, r.mY);
            sCanvas.clipRect(0, 0, r.mW, r.mH);
            if (r.mLp.alpha < 1f) sCanvas.saveLayerAlpha(0, 0, r.mW, r.mH, Math.round(r.mLp.alpha * 255));
            drew = true;
            try {
                r.mView.draw(sCanvas);
            } catch (RuntimeException e) {
                android.util.Log.e("ViewRoot", "drawing the window threw", e);
            }
            sCanvas.restoreToCount(save);
        }
        // a window drawn counts even when its drawing left the generation alone (the screen must lose a closed dialog)
        boolean any = drew || sScreen.getGenerationId() != gen;
        if (any || sPresentedAny) Gfx.present(any ? sScreen.huskNative() : 0);
        sPresentedAny = any;
    }

    // ---- input
    /* Television touch mapping (1.0.32): a TV app navigates by focus and
     * D-pad keys and ignores touches (MarcoTV showed its UI but never
     * reacted). In television uiMode a touch gesture becomes remote
     * input: a tap moves focus to the focusable view under the finger
     * (a tap on the already-focused view, or where nothing focusable
     * sits, is DPAD_CENTER); a swipe emits DPAD direction keys, one per
     * travel segment, so lists scroll; a long press is BACK. A view
     * that is clickable but not focusable still gets its touch (a plain
     * button in a dialog keeps working). */
    private static float sTvDownX, sTvDownY, sTvSegX, sTvSegY;
    private static long sTvDownAt;
    private static boolean sTvSwiped, sTvPassThrough;
    private static View tvFocusableAt(View v, float x, float y) {
        View best = null;
        if (v.getVisibility() == View.VISIBLE && v.isFocusable() && v.isEnabled()
                && x >= 0 && y >= 0 && x < v.getWidth() && y < v.getHeight()) best = v;
        if (v instanceof android.view.ViewGroup) {
            android.view.ViewGroup g = (android.view.ViewGroup) v;
            for (int i = g.getChildCount() - 1; i >= 0; i--) {
                View c = g.getChildAt(i);
                if (c.getVisibility() != View.VISIBLE) continue;
                float cx = x + g.getScrollX() - c.getLeft(), cy = y + g.getScrollY() - c.getTop();
                if (cx >= 0 && cy >= 0 && cx < c.getWidth() && cy < c.getHeight()) {
                    View hit = tvFocusableAt(c, cx, cy);
                    if (hit != null) return hit;
                    break;
                }
            }
        }
        return best;
    }
    private static View tvClickableAt(View v, float x, float y) {
        View best = null;
        if (v.getVisibility() == View.VISIBLE && v.isClickable() && !v.isFocusable()
                && x >= 0 && y >= 0 && x < v.getWidth() && y < v.getHeight()) best = v;
        if (v instanceof android.view.ViewGroup) {
            android.view.ViewGroup g = (android.view.ViewGroup) v;
            for (int i = g.getChildCount() - 1; i >= 0; i--) {
                View c = g.getChildAt(i);
                if (c.getVisibility() != View.VISIBLE) continue;
                float cx = x + g.getScrollX() - c.getLeft(), cy = y + g.getScrollY() - c.getTop();
                if (cx >= 0 && cy >= 0 && cx < c.getWidth() && cy < c.getHeight()) {
                    View hit = tvClickableAt(c, cx, cy);
                    if (hit != null) return hit;
                    break;
                }
            }
        }
        return best;
    }
    private static void tvKey(int code) {
        long t = android.os.SystemClock.uptimeMillis();
        dispatchKey(new KeyEvent(t, t, KeyEvent.ACTION_DOWN, code, 0));
        dispatchKey(new KeyEvent(t, t, KeyEvent.ACTION_UP, code, 0));
    }
    /** Returns true when the gesture was consumed as remote input. */
    private static boolean tvTouch(MotionEvent e) {
        int am = e.getActionMasked();
        if (sTvPassThrough && am != MotionEvent.ACTION_DOWN) {
            if (am == MotionEvent.ACTION_UP || am == MotionEvent.ACTION_CANCEL) sTvPassThrough = false;
            return false;
        }
        float x = e.getRawX(), y = e.getRawY();
        float density = Math.max(1f, husk.Native.density());
        float tapSlop = 24f * density, seg = 100f * density;
        switch (am) {
            case MotionEvent.ACTION_DOWN: {
                sTvDownX = sTvSegX = x; sTvDownY = sTvSegY = y;
                sTvDownAt = android.os.SystemClock.uptimeMillis(); sTvSwiped = false;
                /* A plain clickable (not focusable) view under the finger
                 * keeps the whole gesture as a normal touch. */
                ViewRoot r = keyTarget();
                sTvPassThrough = r != null && tvClickableAt(r.mView, x - r.mX, y - r.mY) != null;
                return !sTvPassThrough;
            }
            case MotionEvent.ACTION_MOVE: {
                float dx = x - sTvSegX, dy = y - sTvSegY;
                if (Math.abs(dx) < seg && Math.abs(dy) < seg) return true;
                sTvSwiped = true;
                if (Math.abs(dx) >= Math.abs(dy)) { tvKey(dx > 0 ? KeyEvent.KEYCODE_DPAD_LEFT : KeyEvent.KEYCODE_DPAD_RIGHT); sTvSegX = x; sTvSegY = y; }
                else { tvKey(dy > 0 ? KeyEvent.KEYCODE_DPAD_UP : KeyEvent.KEYCODE_DPAD_DOWN); sTvSegX = x; sTvSegY = y; }
                return true;
            }
            case MotionEvent.ACTION_UP: {
                if (sTvSwiped) return true;
                float dx = x - sTvDownX, dy = y - sTvDownY;
                if (Math.abs(dx) > tapSlop || Math.abs(dy) > tapSlop) {
                    if (Math.abs(dx) >= Math.abs(dy)) tvKey(dx > 0 ? KeyEvent.KEYCODE_DPAD_LEFT : KeyEvent.KEYCODE_DPAD_RIGHT);
                    else tvKey(dy > 0 ? KeyEvent.KEYCODE_DPAD_UP : KeyEvent.KEYCODE_DPAD_DOWN);
                    return true;
                }
                if (android.os.SystemClock.uptimeMillis() - sTvDownAt > 600) { tvKey(KeyEvent.KEYCODE_BACK); return true; }
                ViewRoot r = keyTarget();
                if (r == null) return true;
                float lx = x - r.mX, ly = y - r.mY;
                View hit = tvFocusableAt(r.mView, lx, ly);
                View focused = r.mView.findFocus();
                if (hit != null && hit != focused) { hit.requestFocus(); return true; }
                tvKey(KeyEvent.KEYCODE_DPAD_CENTER);
                return true;
            }
            case MotionEvent.ACTION_CANCEL:
                return true;
            default:
                return true;
        }
    }
    /** A touch in screen coordinates, to the window it is for. */
    public static boolean dispatchTouch(MotionEvent e) {
        if (husk.Native.uiModeType() == 4 && tvTouch(e)) return true;
        int am = e.getActionMasked();
        /* A POINTER_DOWN with no gesture in flight means its DOWN
           was lost (rotation, queue pressure): deliver it as the
           DOWN it is, or the view hierarchy ignores the whole
           gesture and touch stays dead (1.0.32). */
        if (am == MotionEvent.ACTION_POINTER_DOWN && !sGestureActive) {
            int idx = e.getActionIndex();
            e = MotionEvent.huskObtain(e.getDownTime(), e.getEventTime(), MotionEvent.ACTION_DOWN, 1,
                    new int[]{e.getPointerId(idx)}, new float[]{e.getX(idx)}, new float[]{e.getY(idx)});
            am = MotionEvent.ACTION_DOWN;
        }
        if (am == MotionEvent.ACTION_DOWN) sGestureActive = true;
        if (am == MotionEvent.ACTION_UP || am == MotionEvent.ACTION_CANCEL) sGestureActive = false;
        if (am == MotionEvent.ACTION_DOWN || sTouchTarget == null || sTouchTarget.mRemoved) {
            sTouchTarget = null;
            float x = e.getRawX(), y = e.getRawY();
            for (int i = sRoots.size() - 1; i >= 0; i--) {
                ViewRoot r = sRoots.get(i);
                if (r.mView.getVisibility() != View.VISIBLE || (r.mLp.flags & WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE) != 0) continue;
                boolean inside = x >= r.mX && y >= r.mY && x < r.mX + r.mW && y < r.mY + r.mH;
                boolean modal = (r.mLp.flags & WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL) == 0;
                if (inside || modal) {
                    if (!inside && (r.mLp.flags & WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH) != 0) {
                        MotionEvent o = MotionEvent.obtain(e); o.setAction(MotionEvent.ACTION_OUTSIDE); o.offsetLocation(-r.mX, -r.mY);
                        r.mView.dispatchTouchEvent(o);
                    }
                    sTouchTarget = r;
                    break;
                }
                if ((r.mLp.flags & WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH) != 0 && am == MotionEvent.ACTION_DOWN) {
                    MotionEvent o = MotionEvent.obtain(e); o.setAction(MotionEvent.ACTION_OUTSIDE); o.offsetLocation(-r.mX, -r.mY);
                    r.mView.dispatchTouchEvent(o);
                }
            }
            if (am != MotionEvent.ACTION_DOWN && sTouchTarget == null) return false;
        }
        ViewRoot r = sTouchTarget;
        if (r == null) return false;
        MotionEvent l = MotionEvent.obtain(e);
        l.offsetLocation(-r.mX, -r.mY);
        boolean h = r.mView.dispatchTouchEvent(l);
        if (TOUCH_LOG && am != MotionEvent.ACTION_MOVE)
            android.util.Log.d("Touch", MotionEvent.actionToString(am) + " " + l.getX() + "," + l.getY() + " -> window " + r.mView.getClass().getName() + " at " + r.mX + "," + r.mY + " " + r.mW + "x" + r.mH + ": " + (h ? "handled" : "not handled") + ", under it " + deepest(r.mView, l.getX(), l.getY()));
        if (am == MotionEvent.ACTION_UP || am == MotionEvent.ACTION_CANCEL) sTouchTarget = null;
        return h;
    }
    public static boolean dispatchKey(KeyEvent e) {
        ViewRoot r = keyTarget();
        if (r == null) return false;
        if (r.mView.dispatchKeyEventPreIme(e)) return true;
        return r.mView.dispatchKeyEvent(e);
    }
    /** The window keys go to: the top focusable, visible one (its decor hands them to its activity or dialog). */
    public static ViewRoot keyTarget() {
        for (int i = sRoots.size() - 1; i >= 0; i--) {
            ViewRoot r = sRoots.get(i);
            if (r.focusable() && r.mView.getVisibility() == View.VISIBLE) return r;
        }
        return null;
    }
    public static boolean dispatchGeneric(MotionEvent e) {
        for (int i = sRoots.size() - 1; i >= 0; i--) {
            ViewRoot r = sRoots.get(i);
            if (r.mView.getVisibility() != View.VISIBLE) continue;
            MotionEvent l = MotionEvent.obtain(e);
            l.offsetLocation(-r.mX, -r.mY);
            return r.mView.dispatchGenericMotionEvent(l);
        }
        return false;
    }
    private static android.app.Activity activityOf(android.content.Context c) {
        while (c instanceof android.content.ContextWrapper) {
            if (c instanceof android.app.Activity) return (android.app.Activity) c;
            c = ((android.content.ContextWrapper) c).getBaseContext();
        }
        return null;
    }
    private static final boolean TOUCH_LOG = System.getenv("TL_TOUCH_LOG") != null;
    private static String deepest(View v, float x, float y) {
        String path = v.getClass().getSimpleName();
        while (v instanceof android.view.ViewGroup) {
            android.view.ViewGroup g = (android.view.ViewGroup) v;
            View hit = null;
            for (int i = g.getChildCount() - 1; i >= 0; i--) {
                View c = g.getChildAt(i);
                if (c.getVisibility() != View.VISIBLE) continue;
                float cx = x + g.getScrollX() - c.getLeft(), cy = y + g.getScrollY() - c.getTop();
                if (cx >= 0 && cy >= 0 && cx < c.getWidth() && cy < c.getHeight()) { hit = c; x = cx; y = cy; break; }
            }
            if (hit == null) break;
            v = hit;
            path += " > " + v.getClass().getSimpleName() + (v.isClickable() ? "*" : "");
        }
        return path;
    }

    /** The window touches go to: the top one that takes them (a toast does not). */
    public static ViewRoot topTouchable() {
        for (int i = sRoots.size() - 1; i >= 0; i--) if ((sRoots.get(i).mLp.flags & WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE) == 0) return sRoots.get(i);
        return null;
    }
    public static ViewRoot top() { return sRoots.isEmpty() ? null : sRoots.get(sRoots.size() - 1); }

    // ---- ViewParent (the root of a window has no parent view)
    public boolean isLayoutRequested() { return mLayoutRequested; }
    public void requestTransparentRegion(View child) {}
    public void invalidateChild(View child, Rect r) { scheduleFrame(); }
    public ViewParent invalidateChildInParent(int[] loc, Rect r) { scheduleFrame(); return null; }
    public ViewParent getParent() { return null; }
    public void requestChildFocus(View child, View focused) { setFocused(focused); }
    public void recomputeViewAttributes(View child) {}
    public void clearChildFocus(View child) { setFocused(null); }
    public boolean getChildVisibleRect(View child, Rect r, Point offset) { return r.intersect(0, 0, mW, mH); }
    public View focusSearch(View v, int dir) {
        ArrayList<View> all = new ArrayList<>();
        mView.addFocusables(all, dir);
        if (all.isEmpty()) return null;
        int i = all.indexOf(v);
        if (dir == View.FOCUS_FORWARD || dir == View.FOCUS_DOWN || dir == View.FOCUS_RIGHT) return i + 1 < all.size() ? all.get(i + 1) : null;
        return i > 0 ? all.get(i - 1) : null;
    }
    public void bringChildToFront(View child) {}
    public void focusableViewAvailable(View v) {}
    public boolean showContextMenuForChild(View original) { return showContextMenuForChild(original, 0, 0); }
    public boolean showContextMenuForChild(View original, float x, float y) {
        android.content.Context ctx = original.getContext();
        MenuImpl menu = new MenuImpl(ctx);
        original.createContextMenu(menu);
        if (menu.size() == 0) return false;
        showContextMenuPopup(ctx, original, menu);
        return true;
    }
    public void createContextMenu(ContextMenu menu) {}

    /**
     * The context menu itself: a popup list of the menu's visible items under its header, as the platform shows it.
     * Choosing an item runs it through the menu (checkable state first), then the activity's onContextItemSelected
     * when the item did not handle itself; a submenu replaces the list with its own items.
     */
    private void showContextMenuPopup(android.content.Context ctx, View original, MenuImpl root) {
        float density = ctx.getResources().getDisplayMetrics().density;
        int pad = (int) (16 * density), itemPad = (int) (12 * density);
        android.widget.LinearLayout box = new android.widget.LinearLayout(ctx);
        box.setOrientation(android.widget.LinearLayout.VERTICAL);
        box.setBackgroundColor(0xFFFFFFFF);
        android.widget.TextView header = new android.widget.TextView(ctx);
        header.setPadding(pad, itemPad, pad, itemPad);
        header.setTextSize(16);
        android.widget.ListView list = new android.widget.ListView(ctx);
        box.addView(header);
        box.addView(list, new android.widget.LinearLayout.LayoutParams(-1, 0, 1f));
        final android.widget.PopupWindow popup = new android.widget.PopupWindow(box, (int) (280 * density), (int) (mH * 0.6f), true);
        popup.setOutsideTouchable(true);
        final java.util.ArrayList<MenuImpl.Item> shown = new java.util.ArrayList<>();
        final MenuImpl[] current = { root };
        android.widget.BaseAdapter adapter = new android.widget.BaseAdapter() {
            public int getCount() { return shown.size(); }
            public Object getItem(int i) { return shown.get(i); }
            public long getItemId(int i) { return i; }
            public boolean isEnabled(int i) { return shown.get(i).isEnabled(); }
            public View getView(int i, View convert, ViewGroup parent) {
                android.widget.TextView tv = convert instanceof android.widget.TextView ? (android.widget.TextView) convert : new android.widget.TextView(ctx);
                MenuImpl.Item item = shown.get(i);
                CharSequence title = item.getTitle();
                tv.setText((item.isCheckable() && item.isChecked() ? "✓ " : "") + (title == null ? "" : title));
                tv.setPadding(pad, itemPad, pad, itemPad);
                tv.setTextSize(15);
                tv.setEnabled(item.isEnabled());
                android.graphics.drawable.Drawable icon = item.getIcon();
                if (icon != null) {
                    int s = (int) (24 * density);
                    icon.setBounds(0, 0, s, s);
                    tv.setCompoundDrawables(icon, null, null, null);
                    tv.setCompoundDrawablePadding(itemPad);
                } else tv.setCompoundDrawables(null, null, null, null);
                return tv;
            }
        };
        Runnable refresh = () -> {
            shown.clear();
            for (int i = 0; i < current[0].size(); i++) {
                MenuItem mi = current[0].getItem(i);
                if (mi.isVisible()) shown.add((MenuImpl.Item) mi);
            }
            CharSequence h = current[0].huskHeaderTitle();
            header.setText(h);
            header.setVisibility(h != null || current[0].huskHeaderView() != null ? View.VISIBLE : View.GONE);
            android.graphics.drawable.Drawable hi = current[0].huskHeaderIcon();
            if (hi != null) { int s = (int) (24 * density); hi.setBounds(0, 0, s, s); header.setCompoundDrawables(hi, null, null, null); header.setCompoundDrawablePadding(itemPad); }
            else header.setCompoundDrawables(null, null, null, null);
            adapter.notifyDataSetChanged();
        };
        list.setAdapter(adapter);
        list.setOnItemClickListener((parent, view, position, id) -> {
            MenuImpl.Item item = shown.get(position);
            if (item.hasSubMenu()) { current[0] = (MenuImpl) item.getSubMenu(); refresh.run(); return; }
            boolean handled = current[0].performItemAction(item);
            if (!handled) {
                android.app.Activity act = activityOf(original.getContext());
                if (act != null) act.onMenuItemSelected(Window.FEATURE_CONTEXT_MENU, item);
            }
            popup.dismiss();
        });
        refresh.run();
        popup.showAtLocation(mView, Gravity.CENTER, 0, 0);
    }
    public ActionMode startActionModeForChild(View original, ActionMode.Callback cb) { return null; }
    public void childDrawableStateChanged(View child) {}
    public void requestDisallowInterceptTouchEvent(boolean d) {}
    public boolean requestChildRectangleOnScreen(View child, Rect r, boolean immediate) { return false; }
    public boolean requestSendAccessibilityEvent(View child, android.view.accessibility.AccessibilityEvent e) { return false; }
    public void childHasTransientStateChanged(View child, boolean has) {}
    public void requestFitSystemWindows() { requestApplyInsets(); }
    public ViewParent getParentForAccessibility() { return null; }
    public void notifySubtreeAccessibilityStateChanged(View child, View source, int type) {}
    public boolean canResolveLayoutDirection() { return true; }
    public boolean isLayoutDirectionResolved() { return true; }
    public int getLayoutDirection() { return View.LAYOUT_DIRECTION_LTR; }
    public boolean canResolveTextDirection() { return true; }
    public boolean isTextDirectionResolved() { return true; }
    public int getTextDirection() { return View.TEXT_DIRECTION_FIRST_STRONG; }
    public boolean canResolveTextAlignment() { return true; }
    public boolean isTextAlignmentResolved() { return true; }
    public int getTextAlignment() { return View.TEXT_ALIGNMENT_GRAVITY; }
    public boolean onStartNestedScroll(View child, View target, int axes) { return false; }
    public void onNestedScrollAccepted(View child, View target, int axes) {}
    public void onStopNestedScroll(View target) {}
    public void onNestedScroll(View target, int dxc, int dyc, int dxu, int dyu) {}
    public void onNestedPreScroll(View target, int dx, int dy, int[] consumed) {}
    public boolean onNestedFling(View target, float vx, float vy, boolean consumed) { return false; }
    public boolean onNestedPreFling(View target, float vx, float vy) { return false; }
    public boolean onNestedPrePerformAccessibilityAction(View target, int action, android.os.Bundle args) { return false; }
}
