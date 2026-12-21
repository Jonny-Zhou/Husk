package android.media.session;

import android.os.Bundle;
import android.os.Parcel;
import android.os.Parcelable;
import android.os.SystemClock;
import java.util.ArrayList;
import java.util.List;

/**
 * Playback state snapshot. getPosition extrapolates from the last update
 * time while playing, fast-forwarding or rewinding, as on Android, so a
 * controller polling position sees it advance between state publications.
 */
@SuppressWarnings({"unchecked", "rawtypes", "deprecation"})
public final class PlaybackState implements Parcelable {
    public static final int STATE_NONE = 0;
    public static final int STATE_STOPPED = 1;
    public static final int STATE_PAUSED = 2;
    public static final int STATE_PLAYING = 3;
    public static final int STATE_FAST_FORWARDING = 4;
    public static final int STATE_REWINDING = 5;
    public static final int STATE_BUFFERING = 6;
    public static final int STATE_ERROR = 7;
    public static final int STATE_CONNECTING = 8;
    public static final int STATE_SKIPPING_TO_PREVIOUS = 9;
    public static final int STATE_SKIPPING_TO_NEXT = 10;
    public static final int STATE_SKIPPING_TO_QUEUE_ITEM = 11;

    public static final long ACTION_STOP = 1L;
    public static final long ACTION_PAUSE = 2L;
    public static final long ACTION_PLAY = 4L;
    public static final long ACTION_REWIND = 8L;
    public static final long ACTION_SKIP_TO_PREVIOUS = 16L;
    public static final long ACTION_SKIP_TO_NEXT = 32L;
    public static final long ACTION_FAST_FORWARD = 64L;
    public static final long ACTION_SET_RATING = 128L;
    public static final long ACTION_SEEK_TO = 256L;
    public static final long ACTION_PLAY_PAUSE = 512L;
    public static final long ACTION_PLAY_FROM_MEDIA_ID = 1024L;
    public static final long ACTION_PLAY_FROM_SEARCH = 2048L;
    public static final long ACTION_SKIP_TO_QUEUE_ITEM = 4096L;
    public static final long ACTION_PLAY_FROM_URI = 8192L;
    public static final long ACTION_PREPARE = 16384L;
    public static final long ACTION_PREPARE_FROM_MEDIA_ID = 32768L;
    public static final long ACTION_PREPARE_FROM_SEARCH = 65536L;
    public static final long ACTION_PREPARE_FROM_URI = 131072L;
    public static final long ACTION_SET_PLAYBACK_SPEED = 4194304L;

    public static final long PLAYBACK_POSITION_UNKNOWN = -1L;

    private final int mState;
    private final long mPosition;
    private final long mBufferedPosition;
    private final float mSpeed;
    private final long mActions;
    private final long mUpdateTime;
    private final long mActiveQueueItemId;
    private final CharSequence mErrorMessage;
    private final List<CustomAction> mCustomActions;
    private final Bundle mExtras;

    private PlaybackState(int state, long position, long bufferedPosition, float speed, long actions,
                          long updateTime, long activeQueueItemId, CharSequence errorMessage,
                          List<CustomAction> customActions, Bundle extras) {
        mState = state;
        mPosition = position;
        mBufferedPosition = bufferedPosition;
        mSpeed = speed;
        mActions = actions;
        mUpdateTime = updateTime;
        mActiveQueueItemId = activeQueueItemId;
        mErrorMessage = errorMessage;
        mCustomActions = customActions != null ? customActions : new ArrayList<>();
        mExtras = extras;
    }

    PlaybackState() {
        this(STATE_NONE, PLAYBACK_POSITION_UNKNOWN, 0, 0f, 0, 0, -1, null, null, null);
    }

    private PlaybackState(Parcel in) {
        mState = in.readInt();
        mPosition = in.readLong();
        mBufferedPosition = in.readLong();
        mSpeed = in.readFloat();
        mActions = in.readLong();
        mUpdateTime = in.readLong();
        mActiveQueueItemId = in.readLong();
        mErrorMessage = in.readCharSequence();
        int n = in.readInt();
        mCustomActions = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            CustomAction a = in.readParcelable(CustomAction.class.getClassLoader());
            if (a != null) mCustomActions.add(a);
        }
        mExtras = in.readBundle();
    }

    public static final Creator<PlaybackState> CREATOR = new Creator<PlaybackState>() {
        @Override public PlaybackState createFromParcel(Parcel in) { return new PlaybackState(in); }
        @Override public PlaybackState[] newArray(int size) { return new PlaybackState[size]; }
    };

    @Override public int describeContents() { return 0; }

    @Override public void writeToParcel(Parcel dest, int flags) {
        dest.writeInt(mState);
        dest.writeLong(mPosition);
        dest.writeLong(mBufferedPosition);
        dest.writeFloat(mSpeed);
        dest.writeLong(mActions);
        dest.writeLong(mUpdateTime);
        dest.writeLong(mActiveQueueItemId);
        dest.writeCharSequence(mErrorMessage);
        dest.writeInt(mCustomActions.size());
        for (CustomAction a : mCustomActions) dest.writeParcelable(a, flags);
        dest.writeBundle(mExtras);
    }

    public int getState() { return mState; }

    public long getPosition() {
        if (mState == STATE_PLAYING || mState == STATE_FAST_FORWARDING || mState == STATE_REWINDING) {
            long timeDiff = SystemClock.elapsedRealtime() - mUpdateTime;
            return mPosition + (long) (timeDiff * mSpeed);
        }
        return mPosition;
    }

    public long getBufferedPosition() { return mBufferedPosition; }
    public float getPlaybackSpeed() { return mSpeed; }
    public long getActions() { return mActions; }
    public long getLastPositionUpdateTime() { return mUpdateTime; }
    public long getActiveQueueItemId() { return mActiveQueueItemId; }
    public CharSequence getErrorMessage() { return mErrorMessage; }
    public List<CustomAction> getCustomActions() { return new ArrayList<>(mCustomActions); }
    public Bundle getExtras() { return mExtras; }

    public boolean isActive() {
        return mState != STATE_NONE && mState != STATE_STOPPED && mState != STATE_ERROR;
    }

    @Override public String toString() {
        return "PlaybackState[state=" + mState + " position=" + getPosition()
                + " buffered=" + mBufferedPosition + " speed=" + mSpeed
                + " actions=" + mActions + " queueItem=" + mActiveQueueItemId + "]";
    }

    public static final class Builder {
        private int mState = STATE_NONE;
        private long mPosition = PLAYBACK_POSITION_UNKNOWN;
        private long mBufferedPosition;
        private float mSpeed;
        private long mActions;
        private long mUpdateTime;
        private long mActiveQueueItemId = -1;
        private CharSequence mErrorMessage;
        private final ArrayList<CustomAction> mCustomActions = new ArrayList<>();
        private Bundle mExtras;

        public Builder() {}

        public Builder(PlaybackState state) {
            if (state == null) return;
            mState = state.mState;
            mPosition = state.mPosition;
            mBufferedPosition = state.mBufferedPosition;
            mSpeed = state.mSpeed;
            mActions = state.mActions;
            mUpdateTime = state.mUpdateTime;
            mActiveQueueItemId = state.mActiveQueueItemId;
            mErrorMessage = state.mErrorMessage;
            mCustomActions.addAll(state.mCustomActions);
            mExtras = state.mExtras;
        }

        public Builder setState(int state, long position, float playbackSpeed) {
            return setState(state, position, playbackSpeed, SystemClock.elapsedRealtime());
        }

        public Builder setState(int state, long position, float playbackSpeed, long updateTime) {
            mState = state;
            mPosition = position;
            mSpeed = playbackSpeed;
            mUpdateTime = updateTime;
            return this;
        }

        public Builder setActions(long actions) { mActions = actions; return this; }
        public Builder setActiveQueueItemId(long id) { mActiveQueueItemId = id; return this; }
        public Builder setBufferedPosition(long bufferedPosition) { mBufferedPosition = bufferedPosition; return this; }
        public Builder setErrorMessage(CharSequence errorMessage) { mErrorMessage = errorMessage; return this; }
        public Builder setExtras(Bundle extras) { mExtras = extras; return this; }

        public Builder addCustomAction(CustomAction customAction) {
            if (customAction != null) mCustomActions.add(customAction);
            return this;
        }

        public Builder addCustomAction(String action, String name, int icon) {
            mCustomActions.add(new CustomAction.Builder(action, name, icon).build());
            return this;
        }

        public PlaybackState build() {
            return new PlaybackState(mState, mPosition, mBufferedPosition, mSpeed, mActions,
                    mUpdateTime, mActiveQueueItemId, mErrorMessage,
                    new ArrayList<>(mCustomActions), mExtras);
        }
    }

    public static abstract class CustomAction implements Parcelable {
        protected CustomAction() {}

        public abstract String getAction();
        public abstract CharSequence getName();
        public abstract int getIcon();
        public abstract Bundle getExtras();

        @Override public String toString() {
            return "CustomAction[action=" + getAction() + " name=" + getName() + " icon=" + getIcon() + "]";
        }

        public static final class Builder {
            private final String mAction;
            private final CharSequence mName;
            private final int mIcon;
            private Bundle mExtras;

            public Builder(String action, CharSequence name, int icon) {
                if (action == null) throw new IllegalArgumentException("action cannot be null");
                mAction = action;
                mName = name;
                mIcon = icon;
            }

            public Builder setExtras(Bundle extras) { mExtras = extras; return this; }

            public CustomAction build() {
                final String action = mAction;
                final CharSequence name = mName;
                final int icon = mIcon;
                final Bundle extras = mExtras;
                return new CustomAction() {
                    @Override public String getAction() { return action; }
                    @Override public CharSequence getName() { return name; }
                    @Override public int getIcon() { return icon; }
                    @Override public Bundle getExtras() { return extras; }
                    @Override public int describeContents() { return 0; }
                    @Override public void writeToParcel(Parcel dest, int flags) {
                        dest.writeString(action);
                        dest.writeCharSequence(name);
                        dest.writeInt(icon);
                        dest.writeBundle(extras);
                    }
                };
            }
        }

        public static final Creator<CustomAction> CREATOR = new Creator<CustomAction>() {
            @Override public CustomAction createFromParcel(Parcel in) {
                String action = in.readString();
                CharSequence name = in.readCharSequence();
                int icon = in.readInt();
                Bundle extras = in.readBundle();
                return new Builder(action != null ? action : "", name, icon).setExtras(extras).build();
            }
            @Override public CustomAction[] newArray(int size) { return new CustomAction[size]; }
        };
    }
}
