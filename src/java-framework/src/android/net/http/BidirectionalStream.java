package android.net.http;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;

/** Cronet bidirectional stream surface. The container has no Cronet engine;
 *  streams fail through onFailed with a network error so callers fall back
 *  to their plain HTTP path instead of crashing on a missing method. */
@SuppressWarnings({"unchecked", "rawtypes", "deprecation"})
public abstract class BidirectionalStream {
    public static final int STREAM_PRIORITY_HIGHEST = 4;
    public static final int STREAM_PRIORITY_IDLE = 0;
    public static final int STREAM_PRIORITY_LOW = 2;
    public static final int STREAM_PRIORITY_LOWEST = 1;
    public static final int STREAM_PRIORITY_MEDIUM = 3;

    public BidirectionalStream() {}

    public abstract void start();
    public abstract void read(ByteBuffer buffer);
    public abstract void write(ByteBuffer buffer, boolean endOfStream);
    public abstract void flush();
    public abstract void cancel();
    public abstract boolean isDone();
    public abstract HeaderBlock getHeaders();
    public abstract String getHttpMethod();
    public abstract int getPriority();
    public abstract boolean isDelayRequestHeadersUntilFirstFlushEnabled();
    public abstract int getTrafficStatsTag();
    public abstract boolean hasTrafficStatsTag();
    public abstract int getTrafficStatsUid();
    public abstract boolean hasTrafficStatsUid();

    public interface Callback {
        void onStreamReady(BidirectionalStream stream);
        void onResponseHeadersReceived(BidirectionalStream stream, UrlResponseInfo info);
        void onReadCompleted(BidirectionalStream stream, UrlResponseInfo info, ByteBuffer buffer, boolean endOfStream);
        void onWriteCompleted(BidirectionalStream stream, UrlResponseInfo info, ByteBuffer buffer, boolean endOfStream);
        void onResponseTrailersReceived(BidirectionalStream stream, UrlResponseInfo info, HeaderBlock trailers);
        void onSucceeded(BidirectionalStream stream, UrlResponseInfo info);
        void onFailed(BidirectionalStream stream, UrlResponseInfo info, HttpException error);
        void onCanceled(BidirectionalStream stream, UrlResponseInfo info);
    }

    public static abstract class Builder {
        protected Builder() {}

        public Builder addHeader(String header, String value) { return this; }
        public Builder setPriority(int priority) { return this; }
        public Builder setHttpMethod(String method) { return this; }
        public Builder setDelayRequestHeadersUntilFirstFlushEnabled(boolean delay) { return this; }
        public Builder setTrafficStatsTag(int tag) { return this; }
        public Builder setTrafficStatsUid(int uid) { return this; }
        public abstract BidirectionalStream build();
    }

    /** Concrete builder used by HttpEngine: collects headers, builds a stream that reports failure. */
    static final class FailingBuilder extends Builder {
        private final String url;
        private final String method;
        private final Callback callback;
        private final Executor executor;
        private final List<String[]> headers = new ArrayList<>();
        private int priority = STREAM_PRIORITY_MEDIUM;
        private boolean delayHeaders;
        private int trafficTag;
        private boolean hasTrafficTag;
        private int trafficUid;
        private boolean hasTrafficUid;

        FailingBuilder(String url, String method, Callback callback, Executor executor) {
            this.url = url; this.method = method; this.callback = callback; this.executor = executor;
        }

        @Override public Builder addHeader(String header, String value) { headers.add(new String[]{header, value}); return this; }
        @Override public Builder setPriority(int p) { priority = p; return this; }
        @Override public Builder setDelayRequestHeadersUntilFirstFlushEnabled(boolean d) { delayHeaders = d; return this; }
        @Override public Builder setTrafficStatsTag(int t) { trafficTag = t; hasTrafficTag = true; return this; }
        @Override public Builder setTrafficStatsUid(int u) { trafficUid = u; hasTrafficUid = true; return this; }

        @Override public BidirectionalStream build() {
            return new BidirectionalStream() {
                private volatile boolean done;
                @Override public void start() {
                    Runnable fail = () -> {
                        if (done) return;
                        done = true;
                        if (callback != null) callback.onFailed(this, null,
                                new HttpException("Cronet engine unavailable", null));
                    };
                    if (executor != null) executor.execute(fail); else fail.run();
                }
                @Override public void read(ByteBuffer buffer) {}
                @Override public void write(ByteBuffer buffer, boolean endOfStream) {}
                @Override public void flush() {}
                @Override public void cancel() { done = true; }
                @Override public boolean isDone() { return done; }
                @Override public HeaderBlock getHeaders() {
                    return new HeaderBlock() {
                        @Override public java.util.List getAsList() { return java.util.Collections.emptyList(); }
                        @Override public java.util.Map getAsMap() { return java.util.Collections.emptyMap(); }
                    };
                }
                @Override public String getHttpMethod() { return method; }
                @Override public int getPriority() { return priority; }
                @Override public boolean isDelayRequestHeadersUntilFirstFlushEnabled() { return delayHeaders; }
                @Override public int getTrafficStatsTag() { return trafficTag; }
                @Override public boolean hasTrafficStatsTag() { return hasTrafficTag; }
                @Override public int getTrafficStatsUid() { return trafficUid; }
                @Override public boolean hasTrafficStatsUid() { return hasTrafficUid; }
            };
        }
    }
}
