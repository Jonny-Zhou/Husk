package android.media.session;

import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.media.AudioAttributes;
import android.media.MediaDescription;
import android.media.MediaMetadata;
import android.media.Rating;
import android.media.VolumeProvider;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Parcel;
import android.os.Parcelable;
import android.os.Process;
import android.os.ResultReceiver;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * A media session: the app publishes metadata, playback state and a queue,
 * and controllers drive it through the callback. Husk keeps the whole loop
 * in-process: the token resolves back to this session, MediaController
 * reads the published state and its transport controls dispatch into the
 * callback, and registered controller callbacks are notified on every
 * publication. Active sessions are tracked in a registry MediaSessionManager
 * enumerates.
 */
@SuppressWarnings({"unchecked", "rawtypes", "deprecation"})
public final class MediaSession {
    public static final int FLAG_HANDLES_MEDIA_BUTTONS = 1;
    public static final int FLAG_HANDLES_TRANSPORT_CONTROLS = 2;
    public static final int FLAG_EXCLUSIVE_GLOBAL_PRIORITY = 65536;
    public static final int INVALID_UID = -1;
    public static final int INVALID_PID = -1;

    // ------------------------------------------------------------------ active-session registry

    private static final ArrayList<MediaSession> sActiveSessions = new ArrayList<>();
    private static final CopyOnWriteArrayList<Runnable> sActiveChangedListeners = new CopyOnWriteArrayList<>();

    static void addActiveChangedListener(Runnable listener) {
        if (listener != null && !sActiveChangedListeners.contains(listener))
            sActiveChangedListeners.add(listener);
    }

    static void removeActiveChangedListener(Runnable listener) {
        sActiveChangedListeners.remove(listener);
    }

    static List<MediaSession> activeSessionsSnapshot() {
        synchronized (sActiveSessions) { return new ArrayList<>(sActiveSessions); }
    }

    /** The session media keys go to: the most recently active playing one, else the most recent. */
    static MediaSession prioritySession() {
        synchronized (sActiveSessions) {
            MediaSession fallback = null;
            for (int i = sActiveSessions.size() - 1; i >= 0; i--) {
                MediaSession s = sActiveSessions.get(i);
                if (fallback == null) fallback = s;
                PlaybackState st = s.mPlaybackState;
                if (st != null && st.getState() == PlaybackState.STATE_PLAYING) return s;
            }
            return fallback;
        }
    }

    private static void notifyActiveChanged() {
        for (Runnable r : sActiveChangedListeners) {
            try { r.run(); } catch (Throwable ignored) {}
        }
    }

    // ------------------------------------------------------------------ state

    private final Context mContext;
    private final String mTag;
    private final Bundle mSessionInfo;
    private final Token mToken;
    private final CallbackStub mCallbackStub;

    private Callback mCallback;
    private Handler mCallbackHandler;
    private boolean mActive;
    private boolean mReleased;
    private int mFlags;
    private MediaMetadata mMetadata;
    private PlaybackState mPlaybackState;
    private List<QueueItem> mQueue;
    private CharSequence mQueueTitle;
    private Bundle mExtras;
    private PendingIntent mSessionActivity;
    private PendingIntent mMediaButtonReceiver;
    private ComponentName mMediaButtonBroadcastReceiver;
    private int mRatingType = Rating.RATING_NONE;
    private AudioAttributes mAudioAttributes;
    private VolumeProvider mVolumeProvider;
    private MediaController mController;
    private MediaSessionManager.RemoteUserInfo mCurrentControllerInfo;

    private static final class ControllerCallbackReg {
        final MediaController.Callback callback;
        final Handler handler;
        ControllerCallbackReg(MediaController.Callback cb, Handler h) { callback = cb; handler = h; }
    }

    private final ArrayList<ControllerCallbackReg> mControllerCallbacks = new ArrayList<>();

    public MediaSession(Context context, String tag) {
        this(context, tag, null);
    }

    public MediaSession(Context context, String tag, Bundle sessionInfo) {
        mContext = context;
        mTag = tag;
        mSessionInfo = sessionInfo;
        mToken = new Token(Process.myUid(), null);
        mToken.mSession = this;
        mToken.mBinder = new SessionControllerBinder();
        mCallbackStub = new CallbackStub(this) {};
        try { mAudioAttributes = new AudioAttributes.Builder().build(); } catch (Throwable ignored) {}
    }

    MediaSession() { this(null, null, null); }

    // ------------------------------------------------------------------ identity

    public Token getSessionToken() { return mToken; }

    public MediaController getController() {
        if (mController == null) mController = new MediaController(mContext, mToken);
        return mController;
    }

    String getTag() { return mTag; }

    String getPackageName() {
        try { return mContext != null ? mContext.getPackageName() : null; }
        catch (Throwable t) { return null; }
    }

    Bundle getSessionInfo() { return mSessionInfo; }

    public MediaSessionManager.RemoteUserInfo getCurrentControllerInfo() {
        if (mCurrentControllerInfo != null) return mCurrentControllerInfo;
        return new MediaSessionManager.RemoteUserInfo(getPackageName(), Process.myPid(), Process.myUid());
    }

    public String getCallingPackage() {
        MediaSessionManager.RemoteUserInfo info = getCurrentControllerInfo();
        return info != null ? info.getPackageName() : null;
    }

    // ------------------------------------------------------------------ callback

    public void setCallback(Callback callback) { setCallback(callback, null); }

    public void setCallback(Callback callback, Handler handler) {
        mCallback = callback;
        mCallbackHandler = handler;
    }

    Callback getCallback() { return mCallback; }

    /** Runs a callback dispatch on the callback handler when one is set. */
    void dispatch(Runnable task) {
        dispatch(null, task);
    }

    void dispatch(MediaSessionManager.RemoteUserInfo controllerInfo, Runnable task) {
        Runnable wrapped = () -> {
            MediaSessionManager.RemoteUserInfo previous = mCurrentControllerInfo;
            if (controllerInfo != null) mCurrentControllerInfo = controllerInfo;
            try { task.run(); } catch (Throwable ignored) {}
            finally { mCurrentControllerInfo = previous; }
        };
        Handler h = mCallbackHandler;
        if (h != null) {
            try { if (h.post(wrapped)) return; } catch (Throwable ignored) {}
        }
        wrapped.run();
    }

    // ------------------------------------------------------------------ publication

    public void setActive(boolean active) {
        if (mActive == active) return;
        mActive = active;
        synchronized (sActiveSessions) {
            if (active) {
                if (!sActiveSessions.contains(this)) sActiveSessions.add(this);
            } else {
                sActiveSessions.remove(this);
            }
        }
        notifyActiveChanged();
    }

    public boolean isActive() { return mActive; }

    public void setFlags(int flags) { mFlags = flags; }

    int getFlags() { return mFlags; }

    public void setMetadata(MediaMetadata metadata) {
        mMetadata = metadata;
        notifyControllerCallbacks(cb -> cb.onMetadataChanged(metadata));
    }

    MediaMetadata getMetadata() { return mMetadata; }

    public void setPlaybackState(PlaybackState state) {
        mPlaybackState = state;
        notifyControllerCallbacks(cb -> cb.onPlaybackStateChanged(state));
    }

    PlaybackState getPlaybackState() { return mPlaybackState; }

    public void setQueue(List<QueueItem> queue) {
        mQueue = queue != null ? new ArrayList<>(queue) : null;
        List<QueueItem> snapshot = mQueue;
        notifyControllerCallbacks(cb -> cb.onQueueChanged(snapshot));
    }

    List<QueueItem> getQueue() { return mQueue; }

    public void setQueueTitle(CharSequence title) {
        mQueueTitle = title;
        notifyControllerCallbacks(cb -> cb.onQueueTitleChanged(title));
    }

    CharSequence getQueueTitle() { return mQueueTitle; }

    public void setExtras(Bundle extras) {
        mExtras = extras;
        notifyControllerCallbacks(cb -> cb.onExtrasChanged(extras));
    }

    Bundle getExtras() { return mExtras; }

    public void setSessionActivity(PendingIntent pi) { mSessionActivity = pi; }

    PendingIntent getSessionActivity() { return mSessionActivity; }

    public void setMediaButtonReceiver(PendingIntent pi) { mMediaButtonReceiver = pi; }

    public void setMediaButtonBroadcastReceiver(ComponentName component) {
        mMediaButtonBroadcastReceiver = component;
    }

    public void setRatingType(int type) { mRatingType = type; }

    int getRatingType() { return mRatingType; }

    public void setPlaybackToLocal(AudioAttributes attributes) {
        mAudioAttributes = attributes;
        mVolumeProvider = null;
        notifyAudioInfoChanged();
    }

    public void setPlaybackToRemote(VolumeProvider volumeProvider) {
        mVolumeProvider = volumeProvider;
        if (volumeProvider != null) {
            volumeProvider.setCallback(new VolumeProvider.Callback() {
                @Override public void onVolumeChanged(VolumeProvider provider) {
                    notifyAudioInfoChanged();
                }
            });
        }
        notifyAudioInfoChanged();
    }

    AudioAttributes getAudioAttributes() { return mAudioAttributes; }
    VolumeProvider getVolumeProvider() { return mVolumeProvider; }

    public void notifyRemoteVolumeChanged(VolumeProvider volumeProvider) {
        if (volumeProvider != null) mVolumeProvider = volumeProvider;
        notifyAudioInfoChanged();
    }

    public void sendSessionEvent(String event, Bundle extras) {
        notifyControllerCallbacks(cb -> cb.onSessionEvent(event, extras));
    }

    // ------------------------------------------------------------------ controller callbacks

    void addControllerCallback(MediaController.Callback callback, Handler handler) {
        if (callback == null) return;
        synchronized (mControllerCallbacks) {
            for (ControllerCallbackReg r : mControllerCallbacks) if (r.callback == callback) return;
            mControllerCallbacks.add(new ControllerCallbackReg(callback, handler));
        }
    }

    void removeControllerCallback(MediaController.Callback callback) {
        synchronized (mControllerCallbacks) {
            mControllerCallbacks.removeIf(r -> r.callback == callback);
        }
    }

    Handler handlerForControllerCallback(MediaController.Callback callback) {
        synchronized (mControllerCallbacks) {
            for (ControllerCallbackReg r : mControllerCallbacks)
                if (r.callback == callback) return r.handler;
        }
        return null;
    }

    private interface CallbackAction { void run(MediaController.Callback cb); }

    private void notifyControllerCallbacks(CallbackAction action) {
        if (mReleased) return;
        ArrayList<ControllerCallbackReg> regs;
        synchronized (mControllerCallbacks) { regs = new ArrayList<>(mControllerCallbacks); }
        for (ControllerCallbackReg r : regs) {
            Runnable task = () -> { try { action.run(r.callback); } catch (Throwable ignored) {} };
            if (r.handler != null) {
                try { if (r.handler.post(task)) continue; } catch (Throwable ignored) {}
            }
            task.run();
        }
    }

    private void notifyAudioInfoChanged() {
        MediaController.PlaybackInfo info = getController().getPlaybackInfo();
        notifyControllerCallbacks(cb -> cb.onAudioInfoChanged(info));
    }

    // ------------------------------------------------------------------ lifecycle

    public void release() {
        if (mReleased) return;
        mReleased = true;
        setActive(false);
        notifyControllerCallbacks(cb -> cb.onSessionDestroyed());
        synchronized (mControllerCallbacks) { mControllerCallbacks.clear(); }
        mCallback = null;
    }

    boolean isReleased() { return mReleased; }

    @Override protected void finalize() { release(); }

    // ------------------------------------------------------------------ binder stand-in

    /** The ISessionController binder behind the token; dispatch runs through the session directly. */
    private final class SessionControllerBinder extends Binder implements ISessionController {
        @Override public IBinder asBinder() { return this; }
    }

    // ------------------------------------------------------------------ nested types

    public static final class Token implements Parcelable {
        private final int mUid;
        private ISessionController mBinder;
        private MediaSession mSession;

        public Token(int uid, ISessionController binder) {
            mUid = uid;
            mBinder = binder;
        }

        Token() { this(INVALID_UID, null); }

        private Token(Parcel in) {
            mUid = in.readInt();
        }

        public static final Creator<Token> CREATOR = new Creator<Token>() {
            @Override public Token createFromParcel(Parcel in) { return new Token(in); }
            @Override public Token[] newArray(int size) { return new Token[size]; }
        };

        @Override public int describeContents() { return 0; }

        @Override public void writeToParcel(Parcel dest, int flags) {
            dest.writeInt(mUid);
        }

        public int getUid() { return mUid; }

        public ISessionController getBinder() { return mBinder; }

        MediaSession getSession() { return mSession; }

        @Override public boolean equals(Object o) {
            if (!(o instanceof Token)) return false;
            Token other = (Token) o;
            if (mSession != null || other.mSession != null) return mSession == other.mSession;
            return mUid == other.mUid && mBinder == other.mBinder;
        }

        @Override public int hashCode() {
            return mSession != null ? System.identityHashCode(mSession) : mUid;
        }

        @Override public String toString() { return "MediaSession.Token[uid=" + mUid + "]"; }
    }

    public static final class QueueItem implements Parcelable {
        public static final long UNKNOWN_ID = -1L;

        private final MediaDescription mDescription;
        private final long mQueueId;

        public QueueItem(MediaDescription description, long id) {
            mDescription = description;
            mQueueId = id;
        }

        QueueItem() { this(null, UNKNOWN_ID); }

        private QueueItem(Parcel in) {
            mDescription = in.readParcelable(MediaDescription.class.getClassLoader());
            mQueueId = in.readLong();
        }

        public static final Creator<QueueItem> CREATOR = new Creator<QueueItem>() {
            @Override public QueueItem createFromParcel(Parcel in) { return new QueueItem(in); }
            @Override public QueueItem[] newArray(int size) { return new QueueItem[size]; }
        };

        @Override public int describeContents() { return 0; }

        @Override public void writeToParcel(Parcel dest, int flags) {
            dest.writeParcelable(mDescription, flags);
            dest.writeLong(mQueueId);
        }

        public MediaDescription getDescription() { return mDescription; }
        public long getQueueId() { return mQueueId; }

        @Override public String toString() {
            return "QueueItem[id=" + mQueueId + " description=" + mDescription + "]";
        }
    }

    /**
     * Session callbacks. Every method is a concrete no-op, as in AOSP, so a
     * subclass overriding only the transports it handles dispatches safely.
     */
    public static abstract class Callback {
        public Callback() {}

        public void onCommand(String command, Bundle args, ResultReceiver cb) {}
        public void onCustomAction(String action, Bundle extras) {}
        public void onFastForward() {}
        public boolean onMediaButtonEvent(Intent mediaButtonIntent) { return false; }
        public void onPause() {}
        public void onPlay() {}
        public void onPlayFromMediaId(String mediaId, Bundle extras) {}
        public void onPlayFromSearch(String query, Bundle extras) {}
        public void onPlayFromUri(Uri uri, Bundle extras) {}
        public void onPrepare() {}
        public void onPrepareFromMediaId(String mediaId, Bundle extras) {}
        public void onPrepareFromSearch(String query, Bundle extras) {}
        public void onPrepareFromUri(Uri uri, Bundle extras) {}
        public void onRewind() {}
        public void onSeekTo(long pos) {}
        public void onSetPlaybackSpeed(float speed) {}
        public void onSetRating(Rating rating) {}
        public void onSkipToNext() {}
        public void onSkipToPrevious() {}
        public void onSkipToQueueItem(long id) {}
        public void onStop() {}
    }

    /**
     * The ISessionCallback binder: each remote call lands in the session's
     * Callback with the calling controller recorded for getCallingPackage.
     */
    public static abstract class CallbackStub extends ISessionCallback.Stub {
        private final MediaSession mSession;

        public CallbackStub(MediaSession session) { mSession = session; }

        CallbackStub() { this(null); }

        @Override public IBinder asBinder() { return this; }

        private MediaSessionManager.RemoteUserInfo info(String pkg, int pid, int uid) {
            return new MediaSessionManager.RemoteUserInfo(pkg, pid, uid);
        }

        private void call(String pkg, int pid, int uid, Runnable task) {
            if (mSession == null) return;
            mSession.dispatch(info(pkg, pid, uid), () -> {
                if (mSession.mCallback != null) task.run();
            });
        }

        public void onCommand(String pkg, int pid, int uid, String command, Bundle args, ResultReceiver cb) {
            call(pkg, pid, uid, () -> mSession.mCallback.onCommand(command, args, cb));
        }

        public void onCustomAction(String pkg, int pid, int uid, String action, Bundle extras) {
            call(pkg, pid, uid, () -> mSession.mCallback.onCustomAction(action, extras));
        }

        public void onFastForward(String pkg, int pid, int uid) {
            call(pkg, pid, uid, () -> mSession.mCallback.onFastForward());
        }

        public void onMediaButton(String pkg, int pid, int uid, Intent mediaButtonIntent,
                                            int sequenceNumber, ResultReceiver cb) {
            if (mSession == null) return;
            mSession.dispatch(info(pkg, pid, uid), () -> {
                boolean handled = mSession.mCallback != null
                        && mSession.mCallback.onMediaButtonEvent(mediaButtonIntent);
                if (cb != null) {
                    try { cb.send(handled ? 1 : 0, null); } catch (Throwable ignored) {}
                }
            });
        }

        public void onMediaButtonFromController(String pkg, int pid, int uid, Intent mediaButtonIntent) {
            call(pkg, pid, uid, () -> mSession.mCallback.onMediaButtonEvent(mediaButtonIntent));
        }

        public void onNext(String pkg, int pid, int uid) {
            call(pkg, pid, uid, () -> mSession.mCallback.onSkipToNext());
        }

        public void onPause(String pkg, int pid, int uid) {
            call(pkg, pid, uid, () -> mSession.mCallback.onPause());
        }

        public void onPlay(String pkg, int pid, int uid) {
            call(pkg, pid, uid, () -> mSession.mCallback.onPlay());
        }

        public void onPlayFromMediaId(String pkg, int pid, int uid, String mediaId, Bundle extras) {
            call(pkg, pid, uid, () -> mSession.mCallback.onPlayFromMediaId(mediaId, extras));
        }

        public void onPlayFromSearch(String pkg, int pid, int uid, String query, Bundle extras) {
            call(pkg, pid, uid, () -> mSession.mCallback.onPlayFromSearch(query, extras));
        }

        public void onPlayFromUri(String pkg, int pid, int uid, Uri uri, Bundle extras) {
            call(pkg, pid, uid, () -> mSession.mCallback.onPlayFromUri(uri, extras));
        }

        public void onPrepare(String pkg, int pid, int uid) {
            call(pkg, pid, uid, () -> mSession.mCallback.onPrepare());
        }

        public void onPrepareFromMediaId(String pkg, int pid, int uid, String mediaId, Bundle extras) {
            call(pkg, pid, uid, () -> mSession.mCallback.onPrepareFromMediaId(mediaId, extras));
        }

        public void onPrepareFromSearch(String pkg, int pid, int uid, String query, Bundle extras) {
            call(pkg, pid, uid, () -> mSession.mCallback.onPrepareFromSearch(query, extras));
        }

        public void onPrepareFromUri(String pkg, int pid, int uid, Uri uri, Bundle extras) {
            call(pkg, pid, uid, () -> mSession.mCallback.onPrepareFromUri(uri, extras));
        }

        public void onPrevious(String pkg, int pid, int uid) {
            call(pkg, pid, uid, () -> mSession.mCallback.onSkipToPrevious());
        }

        public void onRate(String pkg, int pid, int uid, Rating rating) {
            call(pkg, pid, uid, () -> mSession.mCallback.onSetRating(rating));
        }

        public void onRewind(String pkg, int pid, int uid) {
            call(pkg, pid, uid, () -> mSession.mCallback.onRewind());
        }

        public void onSeekTo(String pkg, int pid, int uid, long pos) {
            call(pkg, pid, uid, () -> mSession.mCallback.onSeekTo(pos));
        }

        public void onSetPlaybackSpeed(String pkg, int pid, int uid, float speed) {
            call(pkg, pid, uid, () -> mSession.mCallback.onSetPlaybackSpeed(speed));
        }

        public void onSetVolumeTo(String pkg, int pid, int uid, int value, int flags) {
            if (mSession == null) return;
            VolumeProvider vp = mSession.mVolumeProvider;
            if (vp != null) {
                try { vp.onSetVolumeTo(value); } catch (Throwable ignored) {}
            }
        }

        public void onAdjustVolume(String pkg, int pid, int uid, int direction, int flags) {
            if (mSession == null) return;
            VolumeProvider vp = mSession.mVolumeProvider;
            if (vp != null) {
                try { vp.onAdjustVolume(direction); } catch (Throwable ignored) {}
            }
        }

        public void onSkipToTrack(String pkg, int pid, int uid, long id) {
            call(pkg, pid, uid, () -> mSession.mCallback.onSkipToQueueItem(id));
        }

        public void onStop(String pkg, int pid, int uid) {
            call(pkg, pid, uid, () -> mSession.mCallback.onStop());
        }
    }
}
