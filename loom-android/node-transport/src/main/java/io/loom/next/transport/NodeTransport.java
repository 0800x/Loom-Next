package io.loom.next.transport;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import javax.net.ssl.HttpsURLConnection;

/** Public metadata only. Uses platform certificate and hostname verification. */
public final class NodeTransport {
    static final int MAX_BYTES = 128 * 1024;
    private NodeTransport() {}
    public static URI infoUri(String value) {
        URI base = URI.create(value.trim());
        if (!"https".equalsIgnoreCase(base.getScheme()) || base.getHost() == null ||
                base.getUserInfo() != null || base.getRawQuery() != null || base.getRawFragment() != null ||
                (base.getRawPath() != null && !base.getRawPath().isEmpty() && !"/".equals(base.getRawPath())) ||
                base.getPort() == 0 || base.getPort() > 65535) {
            throw new IllegalArgumentException("Expected an HTTPS origin");
        }
        return base.resolve("/api/v1/server/info");
    }
    static String readBounded(InputStream stream) throws IOException { return readBounded(stream, MAX_BYTES); }
    private static String readBounded(InputStream stream, int maxBytes) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[4096];
        int n;
        while ((n = stream.read(buffer)) != -1) {
            if (n > maxBytes - out.size()) throw new IOException("Response too large");
            out.write(buffer, 0, n);
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }
    public static String fetch(String origin) throws IOException {
        return fetchUri(infoUri(origin), MAX_BYTES);
    }
    public static String fetchDiscovery(String origin) throws IOException {
        return fetchUri(infoUri(origin).resolve("/.well-known/loom/server"), 64 * 1024);
    }
    private static String fetchUri(URI uri, int maxBytes) throws IOException {
        HttpsURLConnection conn = (HttpsURLConnection) uri.toURL().openConnection();
        conn.setConnectTimeout(8000);
        conn.setReadTimeout(12000);
        conn.setInstanceFollowRedirects(false);
        conn.setUseCaches(false);
        conn.setRequestMethod("GET");
        conn.setRequestProperty("Accept", "application/json");
        try {
            int status = conn.getResponseCode();
            if (status != 200) throw new IOException("HTTP " + status);
            String type = conn.getContentType();
            if (type == null || !type.split(";", 2)[0].trim().equalsIgnoreCase("application/json"))
                throw new IOException("Unexpected content type");
            if (conn.getContentLength() > maxBytes) throw new IOException("Response too large");
            try (InputStream stream = conn.getInputStream()) { return readBounded(stream, maxBytes); }
        } finally { conn.disconnect(); }
    }
}
