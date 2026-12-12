package com.payflow.outbox;

import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.Arrays;
import java.util.List;

/**
 * Resolves webhook hosts once, rejects non-public addresses and returns the
 * approved addresses for the HTTP client's pinned DNS resolver.
 */
@Component
public class SsrfGuard {

    private final boolean devProfile;

    public SsrfGuard(Environment env) {
        List<String> active = List.of(env.getActiveProfiles());
        this.devProfile = active.contains("dev") || active.contains("test");
    }

    public List<InetAddress> resolvePublic(String url) {
        URI uri = URI.create(url);
        String scheme = uri.getScheme();
        String host = unbracket(uri.getHost());
        if (host == null || host.isBlank() || uri.getRawUserInfo() != null) {
            throw new IllegalStateException("Blocked invalid webhook URL: " + url);
        }
        boolean localHttp = devProfile && "http".equalsIgnoreCase(scheme)
                && "localhost".equalsIgnoreCase(host);
        if (!"https".equalsIgnoreCase(scheme) && !localHttp) {
            throw new IllegalStateException("Blocked non-https webhook URL: " + url);
        }
        try {
            List<InetAddress> addresses = List.of(InetAddress.getAllByName(host));
            if (!localHttp && addresses.stream().anyMatch(address -> !isPublicAddress(address))) {
                throw new IllegalStateException(
                        "Blocked private or non-public webhook target: " + url);
            }
            return addresses;
        } catch (UnknownHostException e) {
            throw new IllegalStateException("Webhook host does not resolve: " + url, e);
        }
    }

    public void requirePublic(String url) {
        resolvePublic(url);
    }

    public boolean isDevProfile() {
        return devProfile;
    }

    static boolean isPublicAddress(InetAddress address) {
        byte[] bytes = address.getAddress();
        if (bytes.length == 4) {
            return isPublicIpv4(bytes, 0);
        }
        if (!(address instanceof Inet6Address)) {
            return false;
        }
        if (isIpv4Mapped(bytes)) {
            return isPublicIpv4(bytes, 12);
        }
        if (isIpv4EmbeddedNat64(bytes)) {
            return isPublicIpv4(bytes, 12);
        }
        if (address.isAnyLocalAddress() || address.isLoopbackAddress()
                || address.isLinkLocalAddress() || address.isSiteLocalAddress()
                || bytes[0] == (byte) 0xff) {
            return false;
        }
        // Only global-unicast 2000::/3 addresses are accepted. This excludes
        // ULA (fc00::/7), including fd00::/8 metadata targets.
        if ((bytes[0] & 0xe0) != 0x20) {
            return false;
        }
        // Exclude documentation and transition ranges that can embed IPv4.
        if (bytes[0] == 0x20 && bytes[1] == 0x01
                && ((bytes[2] == 0x0d && bytes[3] == (byte) 0xb8)
                || (bytes[2] == 0x00 && bytes[3] == 0x00))) {
            return false;
        }
        return !(bytes[0] == 0x20 && bytes[1] == 0x02); // 6to4
    }

    private static boolean isPublicIpv4(byte[] address, int offset) {
        int first = Byte.toUnsignedInt(address[offset]);
        int second = Byte.toUnsignedInt(address[offset + 1]);
        int third = Byte.toUnsignedInt(address[offset + 2]);
        if (first == 0 || first == 10 || first == 127 || first >= 224
                || first == 169 && second == 254
                || first == 172 && second >= 16 && second <= 31
                || first == 192 && (second == 0 || second == 168)
                || first == 192 && second == 0 && third == 2
                || first == 192 && second == 88 && third == 99
                || first == 198 && (second == 18 || second == 19)
                || first == 198 && second == 51 && third == 100
                || first == 203 && second == 0 && third == 113
                || first == 100 && second >= 64 && second <= 127) {
            return false;
        }
        return true;
    }

    private static boolean isIpv4Mapped(byte[] address) {
        for (int i = 0; i < 10; i++) {
            if (address[i] != 0) {
                return false;
            }
        }
        return address[10] == (byte) 0xff && address[11] == (byte) 0xff;
    }

    private static boolean isIpv4EmbeddedNat64(byte[] address) {
        byte[] prefix = new byte[] {0x00, 0x64, (byte) 0xff, (byte) 0x9b};
        return Arrays.equals(Arrays.copyOfRange(address, 0, 4), prefix)
                && allZero(address, 4, 12);
    }

    private static boolean allZero(byte[] bytes, int start, int end) {
        for (int i = start; i < end; i++) {
            if (bytes[i] != 0) {
                return false;
            }
        }
        return true;
    }

    private static String unbracket(String host) {
        if (host != null && host.startsWith("[") && host.endsWith("]")) {
            return host.substring(1, host.length() - 1);
        }
        return host;
    }
}
