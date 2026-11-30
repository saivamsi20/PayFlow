package com.payflow.outbox;

import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.net.InetAddress;
import java.net.URI;
import java.util.List;

/**
 * SSRF guard (FR-5.1): at delivery time, any URL resolving to a private or
 * loopback range is rejected outside the dev profile: 10/8, 172.16/12,
 * 192.168/16, 127/8, 169.254/16.
 */
@Component
public class SsrfGuard {

    private final boolean devProfile;

    public SsrfGuard(Environment env) {
        List<String> active = List.of(env.getActiveProfiles());
        this.devProfile = active.isEmpty() || active.contains("dev");
    }

    public void requirePublic(String url) {
        URI uri = URI.create(url);
        String scheme = uri.getScheme();
        if (!"https".equals(scheme) && !(devProfile && "http".equals(scheme))) {
            throw new IllegalStateException("Blocked non-https webhook URL: " + url);
        }
        if (devProfile && "localhost".equals(uri.getHost())) {
            return;
        }
        try {
            InetAddress[] addresses = InetAddress.getAllByName(uri.getHost());
            for (InetAddress address : addresses) {
                if (address.isSiteLocalAddress()            // 10/8, 172.16/12, 192.168/16
                        || address.isLoopbackAddress()      // 127/8
                        || address.isLinkLocalAddress()     // 169.254/16
                        || address.isAnyLocalAddress()) {
                    throw new IllegalStateException(
                            "Blocked private or loopback webhook target: " + url);
                }
            }
        } catch (java.net.UnknownHostException e) {
            throw new IllegalStateException("Webhook host does not resolve: " + url);
        }
    }

    public boolean isDevProfile() {
        return devProfile;
    }
}
