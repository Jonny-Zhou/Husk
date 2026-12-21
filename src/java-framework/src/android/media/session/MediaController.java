package android.media.session;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.Rating;
import android.media.VolumeProvider;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Parcel;
import android.os.Parcelable;
import android.os.ResultReceiver;
import android.view.KeyEvent;
import java.util.ArrayList;
import java.util.List;

/**
 * Controls a media session. The token resolves back to the session in this
 * process, so getters read what the session published and transport controls
 * dispatch into its callback. Where Android would return null for
 * not-yet-published state (playback state, metadata, queue), Husk returns an
 * empty equivalent -- STATE_NONE, empty metadata, an empty queue -- so
 * controller chains do not null-pointer. A controller whose token came from
 * a parcel (no live session) still answers every getter safely and its
 * transport controls are no-ops.
 */
@SuppressWarnings({"unchecked", "rawtypes", "deprecation"})
public final class MediaController {
    private final Context mContext;
    private final MediaSession.Token mToken;
    private final MediaSession mSession;
    private TransportControls mTransportControls;

    public MediaController(Context context, MediaSession.Token token) {
        if (token == null) throw new IllegalArgumentException("session token cannot be null");
        mContext = context;
        mToken = token;
        mSession = token.getSession();
    }

    // ------------------------------------------------------------------ session state

    public PlaybackState getPlaybackState() {
        PlaybackState state = mSession != null ? mSession.getPlaybackState() : null;
        return state != null ? state : new PlaybackState.Builder().build();
    }

    public MediaMetadata getMetadata() {
        MediaMetadata metadata = mSession != null ? mSession.getMetadata() : null;
        return metadata != null ? metadata : new MediaMetadata.Builder().build();
    }

    public List<MediaSession.QueueItem> getQueue() {
        List<MediaSession.QueueItem> queue = mSession != null ? mSession.getQueue() : null;
        return queue != null ? new ArrayList<>(queue) : new ArrayList<>();
    }

    public CharSequence getQueueTitle() {
        return mSession != null ? mSession.getQueueTitle() : null;
    }

    public Bundle getExtras() {
        Bundle extras = mSession != null ? mSession.getExtras() : null;
        return extras != null ? extras : new Bundle();
    }

    public Bundle getSessionInfo() {
        Bundle info = mSession != null ? mSession.getSessionInfo() : null;
        return info != null ? info : new Bundle();
    }

    public PendingIntent getSessionActivity() {
        return mSession != null ? mSession.getSessionActivity() : null;
    }

    public int getRatingType() {
        return mSession != null ? mSession.getRatingType() : Rating.RATING_NONE;
    }

    public long getFlags() {
        return mSession != null ? mSession.getFlags() : 0L;
    }

    public String getPackageName() {
        if (mSession != null) return mSession.getPackageName();
        try { return mContext != null ? mContext.getPackageName() : null; }
        catch (Throwable t) { return null; }
    }

    public String getTag() {
        return mSession != null ? mSession.getTag() : null;
    }

    public MediaSession.Token getSessionToken() { return mToken; }

    public boolean controlsSameSession(MediaController other) {
        if (other == null) return false;
        if (mSession != null || other.mSession != null) return mSession == other.mSession;
        return mToken.equals(other.mToken);
    }

    // ------------------------------------------------------------------ playback info / volume

    public PlaybackInfo getPlaybackInfo() {
        VolumeProvider provider = mSession != null ? mSession.getVolumeProvider() : null;
        if (provider != null) {
            return new PlaybackInfo(PlaybackInfo.PLAYBACK_TYPE_REMOTE, provider.getVolumeControl(),
                    provider.getMaxVolume(), provider.getCurrentVolume(), null,
                    provider.getVolumeControlId());
        }
        int max = 15, current = 0;
        try {
            AudioManager am = mContext != null
                    ? (AudioManager) mContext.getSystemService(Context.AUDIO_SERVICE) : null;
            if (am != null) {
                max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
                current = am.getStreamVolume(AudioManager.STREAM_MUSIC);
            }
        } catch (Throwable ignored) {}
        AudioAttributes attrs = mSession != null ? mSession.getAudioAttributes() : null;
        return new PlaybackInfo(PlaybackInfo.PLAYBACK_TYPE_LOCAL, VolumeProvider.VOLUME_CONTROL_ABSOLUTE,
                max, current, attrs, null);
    }

    private AudioManager audioManager() {
        try {
            return mContext != null
                    ? (AudioManager) mContext.getSystemService(Context.AUDIO_SERVICE) : null;
        } catch (Throwable t) {
            return null;
        }
    }

    public void adjustVolume(int direction, int flags) {
        VolumeProvider provider = mSession != null ? mSession.getVolumeProvider() : null;
        if (provider != null) {
            try { provider.onAdjustVolume(direction); } catch (Throwable ignored) {}
            return;
        }
        AudioManager am = audioManager();
        if (am != null) {
            try { am.adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, flags); }
            catch (Throwable ignored) {}
        }
    }

    public void setVolumeTo(int value, int flags) {
        VolumeProvider provider = mSession != null ? mSession.getVolumeProvider() : null;
        if (provider != null) {
            try { provider.onSetVolumeTo(value); } catch (Throwable ignored) {}
            return;
        }
        AudioManager am = audioManager();
        if (am != null) {
            try { am.setStreamVolume(AudioManager.STREAM_MUSIC, value, flags); }
            catch (Throwable ignored) {}
        }
    }

    // ------------------------------------------------------------------ dispatch

    public TransportControls getTransportControls() {
        if (mTransportControls == null) mTransportControls = new TransportControls(this);
        return mTransportControls;
    }

    public boolean dispatchMediaButtonEvent(KeyEvent keyEvent) {
        if (mSession == null || keyEvent == null) return false;
        Intent intent = new Intent(Intent.ACTION_MEDIA_BUTTON);
        intent.putExtra(Intent.EXTRA_KEY_EVENT, keyEvent);
        final boolean[] handled = {false};
        mSession.dispatch(() -> {
            MediaSession.Callback cb = mSession.getCallback();
            if (cb != null) handled[0] = cb.onMediaButtonEvent(intent);
        });
        return handled[0];
    }

    public void sendCommand(String command, Bundle args, ResultReceiver cb) {
        if (mSession == null) return;
        mSession.dispatch(() -> {
            MediaSession.Callback callback = mSession.getCallback();
            if (callback != null) callback.onCommand(command, args, cb);
        });
    }

    public void registerCallback(Callback callback) { registerCallback(callback, null); }

    public void registerCallback(Callback callback, Handler handler) {
        if (callback == null) throw new IllegalArgumentException("callback cannot be null");
        if (mSession != null) mSession.addControllerCallback(callback, handler);
    }

    public void unregisterCallback(Callback callback) {
        if (mSession != null) mSession.removeControllerCallback(callback);
    }

    public Handler getHandlerForCallback(Callback callback) {
        return mSession != null ? mSession.handlerForControllerCallback(callback) : null;
    }

    // ------------------------------------------------------------------ nested types

    public static abstract class Callback {
        public Callback() {}

        public void onAudioInfoChanged(PlaybackInfo info) {}
        public void onExtrasChanged(Bundle extras) {}
        public void onMetadataChanged(MediaMetadata metadata) {}
        public void onPlaybackStateChanged(PlaybackState state) {}
        public void onQueueChanged(List<MediaSession.QueueItem> queue) {}
        public void onQueueTitleChanged(CharSequence title) {}
        public void onSessionDestroyed() {}
        public void onSessionEvent(String event, Bundle extras) {}
    }

    public static final class PlaybackInfo implements Parcelable {
        public static final int PLAYBACK_TYPE_LOCAL = 1;
        public static final int PLAYBACK_TYPE_REMOTE = 2;

        private final int mPlaybackType;
        private final int mVolumeControl;
        private final int mMaxVolume;
        private final int mCurrentVolume;
        private final AudioAttributes mAudioAttributes;
        private final String mVolumeControlId;

        public PlaybackInfo(int playbackType, int volumeControl, int maxVolume, int currentVolume,
                            AudioAttributes audioAttributes, String volumeControlId) {
            mPlaybackType = playbackType;
            mVolumeControl = volumeControl;
            mMaxVolume = maxVolume;
            mCurrentVolume = currentVolume;
            mAudioAttributes = audioAttributes;
            mVolumeControlId = volumeControlId;
        }

        PlaybackInfo() { this(PLAYBACK_TYPE_LOCAL, VolumeProvider.VOLUME_CONTROL_ABSOLUTE, 0, 0, null, null); }

        private PlaybackInfo(Parcel in) {
            mPlaybackType = in.readInt();
            mVolumeControl = in.readInt();
            mMaxVolume = in.readInt();
            mCurrentVolume = in.readInt();
            mAudioAttributes = in.readParcelable(AudioAttributes.class.getClassLoader());
            mVolumeControlId = in.readString();
        }

        public static final Creator<PlaybackInfo> CREATOR = new Creator<PlaybackInfo>() {
            @Override public PlaybackInfo createFromParcel(Parcel in) { return new PlaybackInfo(in); }
            @Override public PlaybackInfo[] newArray(int size) { return new PlaybackInfo[size]; }
        };

        @Override public int describeContents() { return 0; }

        @Override public void writeToParcel(Parcel dest, int flags) {
            dest.writeInt(mPlaybackType);
            dest.writeInt(mVolumeControl);
            dest.writeInt(mMaxVolume);
            dest.writeInt(mCurrentVolume);
            dest.writeParcelable(mAudioAttributes, flags);
            dest.writeString(mVolumeControlId);
        }

        public int getPlaybackType() { return mPlaybackType; }
        public int getVolumeControl() { return mVolumeControl; }
        public int getMaxVolume() { return mMaxVolume; }
        public int getCurrentVolume() { return mCurrentVolume; }
        public AudioAttributes getAudioAttributes() { return mAudioAttributes; }
        public String getVolumeControlId() { return mVolumeControlId; }

        @Override public String toString() {
            return "PlaybackInfo[type=" + mPlaybackType + " control=" + mVolumeControl
                    + " volume=" + mCurrentVolume + "/" + mMaxVolume + "]";
        }
    }

    public static final class TransportControls {
        private final MediaController mController;

        TransportControls(MediaController controller) { mController = controller; }

        protected TransportControls() { this(null); }

        private interface Action { void run(MediaSession.Callback cb); }

        private void dispatch(Action action) {
            MediaSession session = mController != null ? mController.mSession : null;
            if (session == null) return;
            session.dispatch(() -> {
                MediaSession.Callback cb = session.getCallback();
                if (cb != null) action.run(cb);
            });
        }

        public void play() { dispatch(cb -> cb.onPlay()); }
        public void pause() { dispatch(cb -> cb.onPause()); }
        public void stop() { dispatch(cb -> cb.onStop()); }
        public void prepare() { dispatch(cb -> cb.onPrepare()); }
        public void fastForward() { dispatch(cb -> cb.onFastForward()); }
        public void rewind() { dispatch(cb -> cb.onRewind()); }
        public void skipToNext() { dispatch(cb -> cb.onSkipToNext()); }
        public void skipToPrevious() { dispatch(cb -> cb.onSkipToPrevious()); }
        public void skipToQueueItem(long id) { dispatch(cb -> cb.onSkipToQueueItem(id)); }
        public void seekTo(long pos) { dispatch(cb -> cb.onSeekTo(pos)); }
        public void setRating(Rating rating) { dispatch(cb -> cb.onSetRating(rating)); }
        public void setPlaybackSpeed(float speed) { dispatch(cb -> cb.onSetPlaybackSpeed(speed)); }

        public void playFromMediaId(String mediaId, Bundle extras) {
            dispatch(cb -> cb.onPlayFromMediaId(mediaId, extras));
        }

        public void playFromSearch(String query, Bundle extras) {
            dispatch(cb -> cb.onPlayFromSearch(query, extras));
        }

        public void playFromUri(Uri uri, Bundle extras) {
            dispatch(cb -> cb.onPlayFromUri(uri, extras));
        }

        public void prepareFromMediaId(String mediaId, Bundle extras) {
            dispatch(cb -> cb.onPrepareFromMediaId(mediaId, extras));
        }

        public void prepareFromSearch(String query, Bundle extras) {
            dispatch(cb -> cb.onPrepareFromSearch(query, extras));
        }

        public void prepareFromUri(Uri uri, Bundle extras) {
            dispatch(cb -> cb.onPrepareFromUri(uri, extras));
        }

        public void sendCustomAction(String action, Bundle extras) {
            dispatch(cb -> cb.onCustomAction(action, extras));
        }

        public void sendCustomAction(PlaybackState.CustomAction customAction, Bundle extras) {
            if (customAction == null) return;
            Bundle merged = new Bundle();
            if (customAction.getExtras() != null) merged.putAll(customAction.getExtras());
            if (extras != null) merged.putAll(extras);
            String action = customAction.getAction();
            dispatch(cb -> cb.onCustomAction(action, merged));
        }
    }
}
