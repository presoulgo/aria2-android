package dev.presoul.streamline;

import java.net.URI;
import java.util.LinkedHashSet;
import java.util.Locale;

final class TrackerList {
    static final String DEFAULT_SOURCE = "https://abcd.520109.xyz";
    private TrackerList() {}
    static String normalize(String body) {
        LinkedHashSet<String> result = new LinkedHashSet<>();
        for (String raw : body.split("[\\r\\n,]+")) {
            String value = raw.trim();
            if (value.length() > 512) continue;
            try {
                URI uri = URI.create(value);
                String scheme = String.valueOf(uri.getScheme()).toLowerCase(Locale.ROOT);
                if (uri.getHost() != null && uri.getUserInfo() == null && uri.getFragment() == null
                    && (scheme.equals("udp") || scheme.equals("http") || scheme.equals("https"))) {
                    result.add(value);
                    if (result.size() == 32) break;
                }
            } catch (IllegalArgumentException ignored) {}
        }
        return String.join(",", result);
    }
}
