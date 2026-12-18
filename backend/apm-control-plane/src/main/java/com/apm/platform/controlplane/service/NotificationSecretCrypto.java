package com.apm.platform.controlplane.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.net.InetAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Locale;

/**
 * Encrypts notification channel secrets at rest (AES-256-GCM) and enforces SSRF-safe URL validation.
 */
@Component
public class NotificationSecretCrypto {

    private static final int GCM_IV_LEN = 12;
    private static final int GCM_TAG_BITS = 128;

    private final SecretKeySpec keySpec;
    private final boolean allowLocalWebhooks;
    private final SecureRandom random = new SecureRandom();

    public NotificationSecretCrypto(
            @Value("${apm.notifications.secrets-key:${APM_SECRETS_KEY:pulsetrace-dev-only-secrets-key-change-me}}") String rawKey,
            @Value("${apm.notifications.allow-local-webhooks:true}") boolean allowLocalWebhooks
    ) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256")
                    .digest(rawKey.getBytes(StandardCharsets.UTF_8));
            this.keySpec = new SecretKeySpec(hash, "AES");
            this.allowLocalWebhooks = allowLocalWebhooks;
        } catch (Exception e) {
            throw new IllegalStateException("Failed to initialize notification secret key", e);
        }
    }

    public String encrypt(String plaintext) {
        try {
            byte[] iv = new byte[GCM_IV_LEN];
            random.nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, keySpec, new GCMParameterSpec(GCM_TAG_BITS, iv));
            byte[] ciphertext = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            byte[] combined = new byte[iv.length + ciphertext.length];
            System.arraycopy(iv, 0, combined, 0, iv.length);
            System.arraycopy(ciphertext, 0, combined, iv.length, ciphertext.length);
            return Base64.getEncoder().encodeToString(combined);
        } catch (Exception e) {
            throw new IllegalStateException("Failed to encrypt notification config", e);
        }
    }

    public String decrypt(String encoded) {
        try {
            byte[] combined = Base64.getDecoder().decode(encoded);
            byte[] iv = new byte[GCM_IV_LEN];
            byte[] ciphertext = new byte[combined.length - GCM_IV_LEN];
            System.arraycopy(combined, 0, iv, 0, GCM_IV_LEN);
            System.arraycopy(combined, GCM_IV_LEN, ciphertext, 0, ciphertext.length);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, keySpec, new GCMParameterSpec(GCM_TAG_BITS, iv));
            return new String(cipher.doFinal(ciphertext), StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new IllegalStateException("Failed to decrypt notification config", e);
        }
    }

    public void validateHttpDestination(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) {
            throw new IllegalArgumentException("Notification URL is required");
        }
        URI uri;
        try {
            uri = URI.create(rawUrl.trim());
        } catch (Exception e) {
            throw new IllegalArgumentException("Invalid notification URL");
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!"http".equals(scheme) && !"https".equals(scheme)) {
            throw new IllegalArgumentException("Only http and https notification URLs are allowed");
        }
        String host = uri.getHost();
        if (host == null || host.isBlank()) {
            throw new IllegalArgumentException("Notification URL must include a valid host");
        }
        String lowerHost = host.toLowerCase(Locale.ROOT);
        if ("169.254.169.254".equals(lowerHost) || lowerHost.endsWith(".internal")) {
            throw new IllegalArgumentException("Blocked metadata/internal destination host");
        }
        try {
            InetAddress addr = InetAddress.getByName(host);
            if (addr.isLinkLocalAddress() || addr.isMulticastAddress() || addr.isAnyLocalAddress()) {
                throw new IllegalArgumentException("Blocked link-local or multicast destination IP");
            }
            if (!allowLocalWebhooks && (addr.isLoopbackAddress() || addr.isSiteLocalAddress())) {
                throw new IllegalArgumentException("Loopback/private network webhooks are disabled");
            }
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException("Unable to resolve notification destination host");
        }
    }

    public static String maskUrl(String rawUrl) {
        try {
            URI uri = URI.create(rawUrl.trim());
            String path = uri.getPath();
            String tail = (path != null && path.length() > 8) ? "/..." + path.substring(path.length() - 6) : "";
            int port = uri.getPort();
            return uri.getScheme() + "://" + uri.getHost() + (port > 0 ? ":" + port : "") + tail;
        } catch (Exception e) {
            return "***";
        }
    }

    public static String maskSecret(String secret) {
        if (secret == null || secret.length() <= 4) {
            return "****";
        }
        return "****" + secret.substring(secret.length() - 4);
    }
}
