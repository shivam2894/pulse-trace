package com.apm.platform.profiling;

import com.apm.platform.controlplane.security.ApiKeyPrincipal;
import com.apm.platform.controlplane.security.TenantContext;
import com.apm.platform.shared.exception.QueryOverloadException;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.multipart.MultipartHttpServletRequest;
import org.springframework.web.util.WebUtils;

import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Hardened profiling ingestion proxy under /api/v1/agents/**.
 * - Protected by ApiKeyAuthenticationFilter and Bucket4jRateLimitFilter.
 * - Unconditionally binds X-Scope-OrgID from ApiKeyPrincipal.tenantId().
 * - Enforces Content-Length bounds, streaming temp-file staging (no heap buffering),
 *   format validation, bounded concurrency, and guaranteed temp-file cleanup.
 */
@RestController
@RequestMapping("/api/v1/agents/profiling")
public class ProfilingIngestController {

    private static final Set<String> ALLOWED_FILE_PART_NAMES = Set.of(
            "profile", "prev_profile", "sample_type_config", "jfr", "pprof"
    );

    private final ProfilingQueryAdapter adapter;

    public ProfilingIngestController(ProfilingQueryAdapter adapter) {
        this.adapter = adapter;
    }

    @PostMapping("/ingest")
    public ResponseEntity<byte[]> ingest(
            HttpServletRequest request,
            Authentication authentication) throws IOException {
        if (authentication == null || !(authentication.getPrincipal() instanceof ApiKeyPrincipal principal)) {
            throw new IllegalStateException("Authenticated ApiKeyPrincipal is required");
        }

        int maxBytes = adapter.getMaxIngestBytes();
        long declaredLength = request.getContentLengthLong();
        if (declaredLength > maxBytes) {
            adapter.recordIngestRejected("oversized_header");
            throw new QueryOverloadException(
                    "PROFILING_PAYLOAD_TOO_LARGE",
                    413,
                    "Profiling upload exceeds maxIngestBytes (" + maxBytes + ")");
        }

        Path stagedFile = Files.createTempFile("pt-prof-ingest-", ".bin");
        try {
            String contentType = request.getContentType();
            long writtenBytes;
            MultipartHttpServletRequest multi = WebUtils.getNativeRequest(request, MultipartHttpServletRequest.class);
            if (multi != null) {
                String boundary = "----PulseTraceBoundary" + UUID.randomUUID().toString().replace("-", "");
                contentType = "multipart/form-data; boundary=" + boundary;
                writtenBytes = streamMultipartToFile(boundary, multi.getParameterMap(), multi.getMultiFileMap(), stagedFile, maxBytes);
            } else {
                writtenBytes = streamInputToFile(request.getInputStream(), stagedFile, maxBytes);
            }

            final String finalContentType = contentType;
            return TenantContext.runWithTenant(principal.tenantId(), () -> {
                ProfilingQueryAdapter.ForwardIngestResult result = adapter.forwardIngestFile(
                        request.getQueryString(),
                        finalContentType,
                        stagedFile,
                        writtenBytes
                );
                return ResponseEntity.status(result.statusCode())
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(result.body());
            });
        } finally {
            Files.deleteIfExists(stagedFile);
        }
    }

    private long streamInputToFile(InputStream in, Path target, int maxBytes) throws IOException {
        long total = 0;
        byte[] buf = new byte[8192];
        try (OutputStream out = new BufferedOutputStream(Files.newOutputStream(target))) {
            int n;
            while ((n = in.read(buf)) != -1) {
                total += n;
                if (total > maxBytes) {
                    adapter.recordIngestRejected("oversized_stream");
                    throw new QueryOverloadException(
                            "PROFILING_PAYLOAD_TOO_LARGE",
                            413,
                            "Profiling upload exceeds maxIngestBytes (" + maxBytes + ")");
                }
                out.write(buf, 0, n);
            }
        }
        if (total == 0) {
            adapter.recordIngestRejected("empty");
            throw new IllegalArgumentException("Profiling payload must not be empty");
        }
        return total;
    }

    private long streamMultipartToFile(
            String boundary,
            Map<String, String[]> params,
            Map<String, List<MultipartFile>> files,
            Path target,
            int maxBytes) throws IOException {
        boolean hasNonEmptyProfilePart = false;
        long total = 0;
        byte[] crlf = "\r\n".getBytes(StandardCharsets.UTF_8);

        try (OutputStream out = new BufferedOutputStream(Files.newOutputStream(target))) {
            for (Map.Entry<String, String[]> entry : params.entrySet()) {
                String safeName = sanitizeHeaderToken(entry.getKey());
                for (String value : entry.getValue()) {
                    total = writeBounded(out, ("--" + boundary + "\r\n").getBytes(StandardCharsets.UTF_8), total, maxBytes);
                    total = writeBounded(out, ("Content-Disposition: form-data; name=\"" + safeName + "\"\r\n\r\n").getBytes(StandardCharsets.UTF_8), total, maxBytes);
                    total = writeBounded(out, value.getBytes(StandardCharsets.UTF_8), total, maxBytes);
                    total = writeBounded(out, crlf, total, maxBytes);
                }
            }

            for (Map.Entry<String, List<MultipartFile>> entry : files.entrySet()) {
                String partName = sanitizeHeaderToken(entry.getKey());
                if (!ALLOWED_FILE_PART_NAMES.contains(partName)) {
                    adapter.recordIngestRejected("invalid_part");
                    throw new IllegalArgumentException("Unsupported profiling multipart field: " + partName);
                }
                for (MultipartFile file : entry.getValue()) {
                    if (file.getSize() > 0) {
                        hasNonEmptyProfilePart = true;
                    }
                    String filename = sanitizeHeaderToken(file.getOriginalFilename() != null ? file.getOriginalFilename() : partName);
                    String partType = sanitizeHeaderToken(file.getContentType() != null ? file.getContentType() : "application/octet-stream");
                    total = writeBounded(out, ("--" + boundary + "\r\n").getBytes(StandardCharsets.UTF_8), total, maxBytes);
                    total = writeBounded(out, ("Content-Disposition: form-data; name=\"" + partName + "\"; filename=\"" + filename + "\"\r\n").getBytes(StandardCharsets.UTF_8), total, maxBytes);
                    total = writeBounded(out, ("Content-Type: " + partType + "\r\n\r\n").getBytes(StandardCharsets.UTF_8), total, maxBytes);
                    try (InputStream is = file.getInputStream()) {
                        byte[] buf = new byte[8192];
                        int n;
                        while ((n = is.read(buf)) != -1) {
                            total += n;
                            if (total > maxBytes) {
                                adapter.recordIngestRejected("oversized_multipart");
                                throw new QueryOverloadException(
                                        "PROFILING_PAYLOAD_TOO_LARGE",
                                        413,
                                        "Profiling upload exceeds maxIngestBytes (" + maxBytes + ")");
                            }
                            out.write(buf, 0, n);
                        }
                    }
                    total = writeBounded(out, crlf, total, maxBytes);
                }
            }

            total = writeBounded(out, ("--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8), total, maxBytes);
        }

        if (!hasNonEmptyProfilePart) {
            adapter.recordIngestRejected("empty_multipart");
            throw new IllegalArgumentException("Multipart profiling upload must contain a non-empty profile part");
        }
        return total;
    }

    private long writeBounded(OutputStream out, byte[] data, long currentTotal, int maxBytes) throws IOException {
        long next = currentTotal + data.length;
        if (next > maxBytes) {
            adapter.recordIngestRejected("oversized_multipart");
            throw new QueryOverloadException(
                    "PROFILING_PAYLOAD_TOO_LARGE",
                    413,
                    "Profiling upload exceeds maxIngestBytes (" + maxBytes + ")");
        }
        out.write(data);
        return next;
    }

    private static String sanitizeHeaderToken(String raw) {
        if (raw == null) return "";
        return raw.replaceAll("[\\r\\n\"\\\\]", "_");
    }
}
