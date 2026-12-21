package android.net;

import android.os.Parcel;
import android.os.Parcelable;

import java.util.concurrent.Executor;

/** Tethering surface: the container cannot tether, so callbacks register
 *  quietly and never fire, and start requests report failure. */
@SuppressWarnings({"unchecked", "rawtypes", "deprecation"})
public class TetheringManager {
    public TetheringManager() {}

    public interface TetheringEventCallback {
        default void onTetheringSupported(boolean supported) {}
        default void onUpstreamChanged(Network network) {}
        default void onClientsChanged(java.util.Collection<TetheringClient> clients) {}
        default void onOffloadStatusChanged(int status) {}
        default void onError(String localInterface, int error) {}
    }

    public interface StartTetheringCallback {
        default void onTetheringStarted() {}
        default void onTetheringFailed(int error) {}
    }

    public static class TetheringClient {
        public TetheringClient() {}
    }

    public static class TetheringRequest implements Parcelable {
        public TetheringRequest() {}
        @Override public int describeContents() { return 0; }
        @Override public void writeToParcel(Parcel dest, int flags) {}
        public static final Creator<TetheringRequest> CREATOR = new Creator<TetheringRequest>() {
            @Override public TetheringRequest createFromParcel(Parcel in) { return new TetheringRequest(); }
            @Override public TetheringRequest[] newArray(int size) { return new TetheringRequest[size]; }
        };
    }

    public void registerTetheringEventCallback(Executor executor, TetheringEventCallback callback) {}
    public void unregisterTetheringEventCallback(TetheringEventCallback callback) {}

    public void startTethering(TetheringRequest request, Executor executor, StartTetheringCallback callback) {
        if (callback != null) {
            Runnable fail = () -> callback.onTetheringFailed(0);
            if (executor != null) executor.execute(fail); else fail.run();
        }
    }

    public void stopTethering(int type) {}
    public boolean isTetheringSupported() { return false; }
}
