package com.apm.platform.controlplane.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.util.Arrays;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

@Component
public class SyntheticUrlValidator {

    private static final Set<String> BLOCKED_HOSTNAMES = Set.of(
            "localhost", "metadata.google.internal", "metadata", "instance-data"
    );

    private final Set<String> devAllowlist;

    public SyntheticUrlValidator(
            @Value("${apm.synthetics.dev-allowlist:}") String devAllowlistRaw) {
        this.devAllowlist = parseAllowlist(devAllowlistRaw);
    }

    public static Set<String> parseAllowlist(String raw) {
        if (raw == null || raw.isBlank()) return Set.of();
        return Arrays.stream(raw.split(","))
                .map(s -> s.trim().toLowerCase(Locale.ROOT))
                .filter(s -> !s.isEmpty() && !s.contains("*"))
                .collect(Collectors.toUnmodifiableSet());
    }

    public void validate(String rawUrl) {
        URI uri;
        try {
            uri = URI.create(rawUrl.trim());
        } catch (Exception e) {
            throw new IllegalArgumentException("Invalid synthetic target URL");
        }
        String scheme = uri.getScheme() != null ? uri.getScheme().toLowerCase(Locale.ROOT) : "";
        if (!"http".equals(scheme) && !"https".equals(scheme)) {
            throw new IllegalArgumentException("Synthetic target URL must use http or https");
        }
        if (uri.getUserInfo() != null && !uri.getUserInfo().isBlank()) {
            throw new IllegalArgumentException("Embedded credentials in synthetic URL are forbidden");
        }
        String host = uri.getHost();
        if (host == null || host.isBlank()) {
            throw new IllegalArgumentException("Synthetic target URL must include a valid host");
        }
        String normHost = host.replaceAll("^\\[|\\]$", "").toLowerCase(Locale.ROOT);
        int port = uri.getPort() > 0 ? uri.getPort() : ("https".equals(scheme) ? 443 : 80);
        String hostPort = normHost + ":" + port;

        if (devAllowlist.contains(hostPort) || devAllowlist.contains(normHost)) {
            return;
        }
        if (BLOCKED_HOSTNAMES.contains(normHost) || normHost.endsWith(".internal") || normHost.endsWith(".local")) {
            throw new IllegalArgumentException("Blocked internal synthetic target host: " + normHost);
        }

        try {
            InetAddress[] resolved = InetAddress.getAllByName(normHost);
            if (resolved.length == 0) {
                throw new IllegalArgumentException("Unable to resolve synthetic target host");
            }
            for (InetAddress addr : resolved) {
                if (isForbiddenAddress(addr)) {
                    throw new IllegalArgumentException("Blocked private, loopback, or metadata IP for synthetic target");
                }
            }
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException("Unable to resolve synthetic target host: " + normHost);
        }
    }

    public static boolean isForbiddenAddress(InetAddress addr) {
        if (addr.isAnyLocalAddress()
                || addr.isLoopbackAddress()
                || addr.isLinkLocalAddress()
                || addr.isSiteLocalAddress()
                || addr.isMulticastAddress()) {
            return true;
        }
        if (addr instanceof Inet6Address) {
            byte[] b = addr.getAddress();
            int first = b[0] & 0xff;
            if ((first & 0xfe) == 0xfc) {
                return true; // IPv6 Unique Local Address fc00::/7
            }
        }
        byte[] raw = addr.getAddress();
        if (raw.length == 4) {
            int a = raw[0] & 0xff;
            int b = raw[1] & 0xff;
            if (a == 0 || a == 10 || a == 127) return true;
            if (a == 100 && b >= 64 && b <= 127) return true; // CGNAT
            if (a == 169 && b == 254) return true; // link-local / cloud metadata
            if (a == 172 && b >= 16 && b <= 31) return true;
            if (a == 192 && b == 168) return true;
        }
        return false;
    }
}
