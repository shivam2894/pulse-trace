package com.apm.platform.controlplane.service;

import com.apm.platform.controlplane.domain.AuditEventEntity;
import com.apm.platform.controlplane.repository.AuditEventRepository;
import jakarta.persistence.criteria.Predicate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.*;
import java.util.regex.Pattern;

@Service
public class AuditService {

    public static final UUID DEFAULT_TENANT_ID = UUID.fromString("00000000-0000-0000-0000-000000000001");
    public static final String OUTCOME_SUCCESS = "SUCCESS";
    public static final String OUTCOME_FAILURE = "FAILURE";

    private static final Logger log = LoggerFactory.getLogger(AuditService.class);
    private static final Pattern SENSITIVE_KEY_PATTERN = Pattern.compile(
            "(?i).*(password|secret|token|apikey|api_key|rawkey|credential|authorization|cookie|session|privatekey|encrypted).*");
    private static final int MAX_DETAIL_VALUE_LENGTH = 512;

    private final AuditEventRepository auditEventRepository;

    public AuditService(AuditEventRepository auditEventRepository) {
        this.auditEventRepository = auditEventRepository;
    }

    public void record(UUID tenantId, String action, String resourceType, UUID resourceId, String actor, Map<String, Object> details) {
        record(tenantId, action, resourceType, resourceId, actor, OUTCOME_SUCCESS, details);
    }

    public void record(
            UUID tenantId,
            String action,
            String resourceType,
            UUID resourceId,
            String actor,
            String outcome,
            Map<String, Object> details
    ) {
        persistEvent(tenantId, action, resourceType, resourceId, actor, outcome, details);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordIsolated(
            UUID tenantId,
            String action,
            String resourceType,
            UUID resourceId,
            String actor,
            String outcome,
            Map<String, Object> details
    ) {
        persistEvent(tenantId, action, resourceType, resourceId, actor, outcome, details);
    }

    public Page<AuditEventDto> query(
            UUID tenantId,
            Instant from,
            Instant to,
            String action,
            String actor,
            String resourceType,
            UUID resourceId,
            String outcome,
            String search,
            int page,
            int size,
            String sortDirection
    ) {
        int safePage = Math.max(0, page);
        int safeSize = Math.min(100, Math.max(1, size));
        Sort.Direction dir = "asc".equalsIgnoreCase(sortDirection) ? Sort.Direction.ASC : Sort.Direction.DESC;
        PageRequest pageable = PageRequest.of(safePage, safeSize, Sort.by(dir, "createdAt").and(Sort.by(dir, "id")));

        Specification<AuditEventEntity> spec = (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            predicates.add(cb.equal(root.get("tenantId"), tenantId));
            if (from != null) {
                predicates.add(cb.greaterThanOrEqualTo(root.get("createdAt"), from));
            }
            if (to != null) {
                predicates.add(cb.lessThanOrEqualTo(root.get("createdAt"), to));
            }
            if (action != null && !action.isBlank()) {
                predicates.add(cb.equal(cb.upper(root.get("action")), action.trim().toUpperCase(Locale.ROOT)));
            }
            if (actor != null && !actor.isBlank()) {
                predicates.add(cb.like(cb.lower(root.get("actor")), "%" + actor.trim().toLowerCase(Locale.ROOT) + "%"));
            }
            if (resourceType != null && !resourceType.isBlank()) {
                predicates.add(cb.equal(cb.upper(root.get("resourceType")), resourceType.trim().toUpperCase(Locale.ROOT)));
            }
            if (resourceId != null) {
                predicates.add(cb.equal(root.get("resourceId"), resourceId));
            }
            if (outcome != null && !outcome.isBlank()) {
                predicates.add(cb.equal(cb.upper(root.get("outcome")), outcome.trim().toUpperCase(Locale.ROOT)));
            }
            if (search != null && !search.isBlank()) {
                String pattern = "%" + search.trim().toLowerCase(Locale.ROOT) + "%";
                predicates.add(cb.or(
                        cb.like(cb.lower(root.get("action")), pattern),
                        cb.like(cb.lower(root.get("actor")), pattern),
                        cb.like(cb.lower(root.get("resourceType")), pattern)
                ));
            }
            return cb.and(predicates.toArray(new Predicate[0]));
        };

        return auditEventRepository.findAll(spec, pageable).map(AuditService::toDto);
    }

    public static String currentActor() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.isAuthenticated() && auth.getName() != null && !auth.getName().isBlank()
                && !"anonymousUser".equals(auth.getName())) {
            return auth.getName();
        }
        return "system";
    }

    public static Map<String, Object> sanitizeDetails(Map<String, Object> details) {
        if (details == null || details.isEmpty()) {
            return null;
        }
        Map<String, Object> sanitized = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : details.entrySet()) {
            String key = entry.getKey();
            if (key == null) {
                continue;
            }
            if (SENSITIVE_KEY_PATTERN.matcher(key).matches()) {
                sanitized.put(key, "[REDACTED]");
                continue;
            }
            sanitized.put(key, sanitizeValue(entry.getValue()));
        }
        return sanitized;
    }

    @SuppressWarnings("unchecked")
    private static Object sanitizeValue(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Map<?, ?> nestedMap) {
            Map<String, Object> typed = new LinkedHashMap<>();
            for (Map.Entry<?, ?> e : nestedMap.entrySet()) {
                if (e.getKey() != null) {
                    typed.put(String.valueOf(e.getKey()), e.getValue());
                }
            }
            return sanitizeDetails(typed);
        }
        if (value instanceof Collection<?> col) {
            List<Object> list = new ArrayList<>(col.size());
            for (Object item : col) {
                list.add(sanitizeValue(item));
            }
            return list;
        }
        if (value instanceof String s) {
            if (s.length() > MAX_DETAIL_VALUE_LENGTH) {
                return s.substring(0, MAX_DETAIL_VALUE_LENGTH) + "...[truncated]";
            }
            return s;
        }
        return value;
    }

    private void persistEvent(
            UUID tenantId,
            String action,
            String resourceType,
            UUID resourceId,
            String actor,
            String outcome,
            Map<String, Object> details
    ) {
        try {
            AuditEventEntity event = new AuditEventEntity();
            event.setTenantId(tenantId != null ? tenantId : DEFAULT_TENANT_ID);
            event.setAction(action);
            event.setResourceType(resourceType);
            event.setResourceId(resourceId);
            event.setActor(actor != null && !actor.isBlank() ? actor : "system");
            event.setOutcome(OUTCOME_FAILURE.equalsIgnoreCase(outcome) ? OUTCOME_FAILURE : OUTCOME_SUCCESS);
            event.setCorrelationId(resolveCorrelationId());
            event.setDetailsJson(sanitizeDetails(details));
            auditEventRepository.save(event);
        } catch (RuntimeException ex) {
            log.error("Failed to persist audit event action={} resourceType={} outcome={}: {}",
                    action, resourceType, outcome, ex.getMessage());
            throw ex;
        }
    }

    private static String resolveCorrelationId() {
        for (String key : List.of("traceId", "trace_id", "requestId", "correlationId")) {
            String val = MDC.get(key);
            if (val != null && !val.isBlank()) {
                return val.length() > 128 ? val.substring(0, 128) : val;
            }
        }
        return null;
    }

    private static AuditEventDto toDto(AuditEventEntity e) {
        return new AuditEventDto(
                e.getId(),
                e.getTenantId(),
                e.getAction(),
                e.getResourceType(),
                e.getResourceId(),
                e.getActor(),
                e.getOutcome(),
                e.getCorrelationId(),
                e.getDetailsJson(),
                e.getCreatedAt()
        );
    }

    public record AuditEventDto(
            UUID id,
            UUID tenantId,
            String action,
            String resourceType,
            UUID resourceId,
            String actor,
            String outcome,
            String correlationId,
            Map<String, Object> details,
            Instant createdAt
    ) {
    }
}
