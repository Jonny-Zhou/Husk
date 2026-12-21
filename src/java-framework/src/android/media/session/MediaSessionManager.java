package android.media.session;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Binder;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Process;
import android.os.UserHandle;
import android.view.KeyEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;

/**
 * Enumerates active media sessions and routes media keys to them. In Husk's
 * single-app guest every session belongs to the app itself, so active
 * sessions are always visible and trusted, and dispatched media keys land
 * in the priority session's callback as media-button intents.
 */
@SuppressWarnings({"unchecked", "rawtypes", "deprecation"})
public final class MediaSessionManager {
    public static final int RESULT_MEDIA_KEY_NOT_HANDLED = 0;
    public static final int RESULT_MEDIA_KEY_HANDLED = 1;

    private final Context mContext;

    private static final class ActiveSessionsReg {
        final OnActiveSessionsChangedListener listener;
        final Executor executor;
        final Handler handler;
        ActiveSessionsReg(OnActiveSessionsChangedListener l, Executor ex, Handler h) {
            listener = l; executor = ex; handler = h;
        }
    }

    private final ArrayList<ActiveSessionsReg> mActiveListeners = new ArrayList<>();
    private final Runnable mActiveChangedHook = this::dispatchActiveSessionsChanged;
    private String mCustomMediaKeyDispatcher;
    private String mCustomMediaSessionPolicyProvider;

    public MediaSessionManager(Context context) {
        mContext = context;
        MediaSession.addActiveChangedListener(mActiveChangedHook);
    }

    MediaSessionManager() { this(null); }

    // ------------------------------------------------------------------ active sessions

    private List<MediaController> controllersForActiveSessions() {
        ArrayList<MediaController> out = new ArrayList<>();
        for (MediaSession s : MediaSession.activeSessionsSnapshot())
            out.add(new MediaController(mContext, s.getSessionToken()));
        return out;
    }

    public List<MediaController> getActiveSessions(ComponentName notificationListener) {
        return controllersForActiveSessions();
    }

    public List<MediaController> getActiveSessionsForUser(ComponentName notificationListener,
                                                           UserHandle userHandle) {
        return controllersForActiveSessions();
    }

    private void dispatchActiveSessionsChanged() {
        ArrayList<ActiveSessionsReg> regs;
        synchronized (mActiveListeners) { regs = new ArrayList<>(mActiveListeners); }
        if (regs.isEmpty()) return;
        List<MediaController> controllers = controllersForActiveSessions();
        for (ActiveSessionsReg r : regs) {
            Runnable task = () -> {
                try { r.listener.onActiveSessionsChanged(controllers); } catch (Throwable ignored) {}
            };
            if (r.executor != null) { try { r.executor.execute(task); continue; } catch (Throwable ignored) {} }
            if (r.handler != null) { try { if (r.handler.post(task)) continue; } catch (Throwable ignored) {} }
            task.run();
        }
    }

    private void addActiveListener(OnActiveSessionsChangedListener listener, Executor executor, Handler handler) {
        if (listener == null) return;
        synchronized (mActiveListeners) {
            for (ActiveSessionsReg r : mActiveListeners) if (r.listener == listener) return;
            mActiveListeners.add(new ActiveSessionsReg(listener, executor, handler));
        }
    }

    public void addOnActiveSessionsChangedListener(OnActiveSessionsChangedListener listener,
                                                   ComponentName notificationListener) {
        addActiveListener(listener, null, null);
    }

    public void addOnActiveSessionsChangedListener(OnActiveSessionsChangedListener listener,
                                                   ComponentName notificationListener, Handler handler) {
        addActiveListener(listener, null, handler);
    }

    public void addOnActiveSessionsChangedListener(ComponentName notificationListener, UserHandle userHandle,
                                                   Executor executor,
                                                   OnActiveSessionsChangedListener listener) {
        addActiveListener(listener, executor, null);
    }

    public void removeOnActiveSessionsChangedListener(OnActiveSessionsChangedListener listener) {
        synchronized (mActiveListeners) {
            mActiveListeners.removeIf(r -> r.listener == listener);
        }
    }

    // ------------------------------------------------------------------ media key routing

    private static Intent mediaButtonIntent(KeyEvent event) {
        Intent intent = new Intent(Intent.ACTION_MEDIA_BUTTON);
        intent.putExtra(Intent.EXTRA_KEY_EVENT, event);
        return intent;
    }

    private static boolean dispatchToSession(MediaSession session, KeyEvent event) {
        if (session == null || event == null) return false;
        final boolean[] handled = {false};
        session.dispatch(() -> {
            MediaSession.Callback cb = session.getCallback();
            if (cb != null) handled[0] = cb.onMediaButtonEvent(mediaButtonIntent(event));
        });
        return handled[0];
    }

    public void dispatchMediaKeyEvent(KeyEvent event, boolean asSystemService) {
        dispatchToSession(MediaSession.prioritySession(), event);
    }

    public void dispatchMediaKeyEventAsSystemService(KeyEvent event) {
        dispatchToSession(MediaSession.prioritySession(), event);
    }

    public boolean dispatchMediaKeyEventToSessionAsSystemService(KeyEvent event, MediaSession.Token token) {
        return dispatchToSession(token != null ? token.getSession() : null, event);
    }

    public void dispatchVolumeKeyEvent(KeyEvent event, int stream, boolean asSystemService) {
        adjustVolumeForKey(MediaSession.prioritySession(), event);
    }

    public void dispatchVolumeKeyEventAsSystemService(KeyEvent event, int stream) {
        adjustVolumeForKey(MediaSession.prioritySession(), event);
    }

    public void dispatchVolumeKeyEventToSessionAsSystemService(KeyEvent event, int stream,
                                                                MediaSession.Token token) {
        adjustVolumeForKey(token != null ? token.getSession() : null, event);
    }

    private void adjustVolumeForKey(MediaSession session, KeyEvent event) {
        if (session == null || event == null) return;
        if (event.getAction() != KeyEvent.ACTION_DOWN) return;
        int direction;
        switch (event.getKeyCode()) {
            case KeyEvent.KEYCODE_VOLUME_UP: direction = android.media.AudioManager.ADJUST_RAISE; break;
            case KeyEvent.KEYCODE_VOLUME_DOWN: direction = android.media.AudioManager.ADJUST_LOWER; break;
            case KeyEvent.KEYCODE_VOLUME_MUTE: direction = android.media.AudioManager.ADJUST_TOGGLE_MUTE; break;
            default: return;
        }
        session.getController().adjustVolume(direction, 0);
    }

    public void dispatchAdjustVolume(int suggestedStream, int direction, int flags) {
        MediaSession session = MediaSession.prioritySession();
        if (session != null) session.getController().adjustVolume(direction, flags);
    }

    public MediaSession.Token getMediaKeyEventSession() {
        MediaSession s = MediaSession.prioritySession();
        return s != null ? s.getSessionToken() : null;
    }

    public String getMediaKeyEventSessionPackageName() {
        MediaSession s = MediaSession.prioritySession();
        return s != null ? s.getPackageName() : null;
    }

    public boolean isGlobalPriorityActive() {
        for (MediaSession s : MediaSession.activeSessionsSnapshot())
            if ((s.getFlags() & MediaSession.FLAG_EXCLUSIVE_GLOBAL_PRIORITY) != 0) return true;
        return false;
    }

    // ------------------------------------------------------------------ trust / policy surface

    public boolean isTrustedForMediaControl(RemoteUserInfo userInfo) {
        return userInfo != null && userInfo.getUid() == Process.myUid();
    }

    public int getSessionPolicies(MediaSession.Token token) { return 0; }
    public void setSessionPolicies(MediaSession.Token token, int policies) {}

    public boolean hasCustomMediaKeyDispatcher(String packageName) { return false; }
    public void setCustomMediaKeyDispatcher(String packageName) { mCustomMediaKeyDispatcher = packageName; }
    public boolean hasCustomMediaSessionPolicyProvider(String packageName) { return false; }
    public void setCustomMediaSessionPolicyProvider(String packageName) {
        mCustomMediaSessionPolicyProvider = packageName;
    }

    public ISession createSession(MediaSession.CallbackStub callback, String tag, Bundle sessionInfo) {
        final Binder binder = new Binder();
        return new ISession() {
            @Override public IBinder asBinder() { return binder; }
        };
    }

    // ------------------------------------------------------------------ listeners with no system source

    public void addOnMediaKeyEventDispatchedListener(Executor executor,
                                                     OnMediaKeyEventDispatchedListener listener) {}
    public void removeOnMediaKeyEventDispatchedListener(OnMediaKeyEventDispatchedListener listener) {}

    public void addOnMediaKeyEventSessionChangedListener(Executor executor,
                                                         OnMediaKeyEventSessionChangedListener listener) {}
    public void removeOnMediaKeyEventSessionChangedListener(OnMediaKeyEventSessionChangedListener listener) {}

    public void setOnMediaKeyListener(OnMediaKeyListener listener, Handler handler) {}
    public void setOnVolumeKeyLongPressListener(OnVolumeKeyLongPressListener listener, Handler handler) {}

    public void registerRemoteSessionCallback(Executor executor, RemoteSessionCallback callback) {}
    public void unregisterRemoteSessionCallback(RemoteSessionCallback callback) {}

    public List<android.media.Session2Token> getSession2Tokens() { return new ArrayList<>(); }
    public void notifySession2Created(android.media.Session2Token token) {}

    public void addOnSession2TokensChangedListener(OnSession2TokensChangedListener listener) {}
    public void addOnSession2TokensChangedListener(OnSession2TokensChangedListener listener, Handler handler) {}
    public void addOnSession2TokensChangedListener(UserHandle userHandle,
                                                   OnSession2TokensChangedListener listener,
                                                   Executor executor) {}
    public void removeOnSession2TokensChangedListener(OnSession2TokensChangedListener listener) {}

    // ------------------------------------------------------------------ listener types

    public interface OnActiveSessionsChangedListener {
        void onActiveSessionsChanged(List<MediaController> controllers);
    }

    public interface OnMediaKeyEventDispatchedListener {
        void onMediaKeyEventDispatched(KeyEvent event, String packageName, MediaSession.Token sessionToken);
    }

    public interface OnMediaKeyEventSessionChangedListener {
        void onMediaKeyEventSessionChanged(String packageName, MediaSession.Token sessionToken);
    }

    public interface OnMediaKeyListener {
        boolean onMediaKey(KeyEvent event);
    }

    public interface OnSession2TokensChangedListener {
        void onSession2TokensChanged(List<android.media.Session2Token> tokens);
    }

    public interface OnVolumeKeyLongPressListener {
        void onVolumeKeyLongPress(KeyEvent event);
    }

    public interface RemoteSessionCallback {
        void onDefaultRemoteSessionChanged(MediaSession.Token token);
        void onVolumeChanged(MediaSession.Token token, int volume);
    }

    /** The package, pid and uid of a controller. */
    public static final class RemoteUserInfo {
        private final String mPackage;
        private final int mPid;
        private final int mUid;

        public RemoteUserInfo(String packageName, int pid, int uid) {
            mPackage = packageName;
            mPid = pid;
            mUid = uid;
        }

        public String getPackageName() { return mPackage; }
        public int getPid() { return mPid; }
        public int getUid() { return mUid; }

        @Override public boolean equals(Object o) {
            if (!(o instanceof RemoteUserInfo)) return false;
            RemoteUserInfo r = (RemoteUserInfo) o;
            return java.util.Objects.equals(mPackage, r.mPackage) && mPid == r.mPid && mUid == r.mUid;
        }

        @Override public int hashCode() { return java.util.Objects.hash(mPackage, mPid, mUid); }

        @Override public String toString() {
            return "RemoteUserInfo[package=" + mPackage + " pid=" + mPid + " uid=" + mUid + "]";
        }
    }
}
