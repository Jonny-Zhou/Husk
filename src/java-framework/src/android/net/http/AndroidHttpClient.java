package android.net.http;

import android.content.Context;

import org.apache.http.HttpHost;
import org.apache.http.HttpRequest;
import org.apache.http.HttpResponse;
import org.apache.http.client.HttpClient;
import org.apache.http.client.methods.HttpUriRequest;
import org.apache.http.conn.ClientConnectionManager;
import org.apache.http.params.HttpParams;
import org.apache.http.protocol.HttpContext;

import java.io.IOException;

/** Legacy Apache client stand-in: present so old code links; execution is not provided (apps use HttpURLConnection/OkHttp). */
public class AndroidHttpClient implements HttpClient {
    private AndroidHttpClient() {}

    public static AndroidHttpClient newInstance(String userAgent) { return new AndroidHttpClient(); }
    public static AndroidHttpClient newInstance(String userAgent, Context context) { return new AndroidHttpClient(); }

    public void close() {}
    public HttpParams getParams() { return null; }
    public ClientConnectionManager getConnectionManager() { return null; }

    public HttpResponse execute(HttpUriRequest request) throws IOException {
        throw new IOException("AndroidHttpClient is not available");
    }
    public HttpResponse execute(HttpUriRequest request, HttpContext context) throws IOException {
        throw new IOException("AndroidHttpClient is not available");
    }
    public HttpResponse execute(HttpHost target, HttpRequest request) throws IOException {
        throw new IOException("AndroidHttpClient is not available");
    }
    public HttpResponse execute(HttpHost target, HttpRequest request, HttpContext context) throws IOException {
        throw new IOException("AndroidHttpClient is not available");
    }

    public static void modifyRequestToAcceptGzipResponse(HttpRequest request) {}
    public static java.io.InputStream getUngzippedContent(org.apache.http.HttpEntity entity) throws IOException {
        return entity == null ? null : entity.getContent();
    }
    public void setRequestInterceptor(org.apache.http.HttpRequestInterceptor interceptor) {}
    public void setResponseInterceptor(org.apache.http.HttpResponseInterceptor interceptor) {}
    public static String getDefaultUserAgent() { return "Mozilla/5.0"; }
}
