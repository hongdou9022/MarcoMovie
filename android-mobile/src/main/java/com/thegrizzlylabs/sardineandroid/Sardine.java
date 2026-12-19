package com.thegrizzlylabs.sardineandroid;

import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Map;

public interface Sardine {
    void setCredentials(String username, String password);

    void setCredentials(String username, String password, boolean isPreemptive);

    List<DavResource> list(String url) throws IOException;

    List<DavResource> list(String url, int depth) throws IOException;

    InputStream get(String url) throws IOException;

    InputStream get(String url, Map<String, String> headers) throws IOException;

    boolean exists(String url) throws IOException;
}
