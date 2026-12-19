package org.apache.http.client;
import org.apache.http.HttpHost;
import org.apache.http.HttpRequest;
import org.apache.http.HttpResponse;
import org.apache.http.client.methods.HttpUriRequest;
import org.apache.http.params.HttpParams;
import java.io.IOException;
public interface HttpClient {
    HttpParams getParams();
    org.apache.http.conn.ClientConnectionManager getConnectionManager();
    HttpResponse execute(HttpUriRequest request) throws IOException;
    HttpResponse execute(HttpUriRequest request, org.apache.http.protocol.HttpContext context) throws IOException;
    HttpResponse execute(HttpHost target, HttpRequest request) throws IOException;
    HttpResponse execute(HttpHost target, HttpRequest request, org.apache.http.protocol.HttpContext context) throws IOException;
}
