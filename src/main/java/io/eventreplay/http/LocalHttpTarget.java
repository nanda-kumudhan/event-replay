package io.eventreplay.http;

import java.net.URI;
import java.util.Objects;

/** Only an explicitly configured numeric loopback address is permitted; no DNS lookup is needed. */
public final class LocalHttpTarget {
    private LocalHttpTarget() { }
    public static URI requireEndpoint(URI uri) {
        Objects.requireNonNull(uri, "endpoint is required");
        if (!"http".equals(uri.getScheme()) || !("127.0.0.1".equals(uri.getHost()) || "[::1]".equals(uri.getHost()))
                || uri.getPort() < 1 || uri.getPort() > 65535 || uri.getUserInfo() != null
                || uri.getRawQuery() != null || uri.getRawFragment() != null
                || uri.getPath() == null || !uri.getPath().startsWith("/")) {
            throw new IllegalArgumentException("configure an explicit local test endpoint: http://127.0.0.1:<port>/<path> or http://[::1]:<port>/<path>");
        }
        return uri;
    }

}
