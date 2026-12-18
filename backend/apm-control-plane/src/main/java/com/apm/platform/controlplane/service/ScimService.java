package com.apm.platform.controlplane.service;

import com.apm.platform.controlplane.domain.RoleEntity;
import com.apm.platform.controlplane.domain.UserEntity;
import com.apm.platform.controlplane.repository.RoleRepository;
import com.apm.platform.controlplane.repository.UserRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * RFC 7643 / RFC 7644 SCIM 2.0 User & Group provisioning service mapped onto PulseTrace
 * UserEntity and RoleEntity with immediate authVersion session invalidation.
 */
@Service
public class ScimService {

    public static final String SCHEMA_USER = "urn:ietf:params:scim:schemas:core:2.0:User";
    public static final String SCHEMA_GROUP = "urn:ietf:params:scim:schemas:core:2.0:Group";
    public static final String SCHEMA_LIST = "urn:ietf:params:scim:api:messages:2.0:ListResponse";
    public static final String SCHEMA_PATCH = "urn:ietf:params:scim:api:messages:2.0:PatchOp";
    public static final String SCHEMA_ERROR = "urn:ietf:params:scim:api:messages:2.0:Error";

    private static final Pattern FILTER_PATTERN = Pattern.compile(
            "^\\s*(userName|externalId|displayName|active)\\s+eq\\s+(?:\"([^\"]*)\"|(true|false))\\s*$",
            Pattern.CASE_INSENSITIVE);

    private final UserRepository userRepo;
    private final RoleRepository roleRepo;
    private final AuditService auditService;

    public ScimService(UserRepository userRepo, RoleRepository roleRepo, AuditService auditService) {
        this.userRepo = userRepo;
        this.roleRepo = roleRepo;
        this.auditService = auditService;
    }

    public static class ScimException extends RuntimeException {
        private final int status;
        private final String scimType;

        public ScimException(int status, String scimType, String detail) {
            super(detail);
            this.status = status;
            this.scimType = scimType;
        }

        public int getStatus() { return status; }
        public String getScimType() { return scimType; }
    }

    public Map<String, Object> listUsers(UUID tenantId, String filter, int startIndex, int count) {
        List<UserEntity> all = userRepo.findAllByTenantIdOrderByCreatedAtAsc(tenantId);
        List<UserEntity> filtered = applyUserFilter(all, filter);
        return paginate(filtered.stream().map(this::toScimUser).toList(), startIndex, count);
    }

    public Map<String, Object> getUser(UUID tenantId, UUID id) {
        UserEntity user = userRepo.findByIdAndTenantId(id, tenantId)
                .orElseThrow(() -> new ScimException(404, null, "User not found: " + id));
        return toScimUser(user);
    }

    @Transactional
    public Map<String, Object> createUser(UUID tenantId, String actor, Map<String, Object> body) {
        String userName = asString(body.get("userName"));
        if (userName == null || userName.isBlank()) {
            throw new ScimException(400, "invalidValue", "userName is required");
        }
        userName = userName.trim();
        if (userRepo.findByTenantIdAndUsername(tenantId, userName).isPresent()) {
            throw new ScimException(409, "uniqueness", "User already exists: " + userName);
        }

        UserEntity user = new UserEntity();
        user.setTenantId(tenantId);
        user.setUsername(userName);
        user.setExternalId(asString(body.get("externalId")));
        user.setDisplayName(resolveDisplayName(body, userName));
        user.setEmail(extractPrimaryEmail(body));
        user.setAuthProvider("SCIM");
        user.setProvisioningSource("SCIM");
        boolean active = body.get("active") == null || Boolean.TRUE.equals(body.get("active"));
        user.setStatus(active ? "ACTIVE" : "DISABLED");
        user.setLastSyncedAt(Instant.now());

        RoleEntity defaultViewer = roleRepo.findByName("VIEWER")
                .orElseThrow(() -> new IllegalStateException("VIEWER role missing"));
        user.setRoles(new HashSet<>(Set.of(defaultViewer)));

        UserEntity saved = userRepo.save(user);
        auditService.record(tenantId, "SCIM_USER_CREATED", "USER", saved.getId(), actor,
                Map.of("username", saved.getUsername(), "active", active));
        return toScimUser(saved);
    }

    @Transactional
    public Map<String, Object> replaceUser(UUID tenantId, UUID id, String actor, Map<String, Object> body) {
        UserEntity user = userRepo.findByIdAndTenantId(id, tenantId)
                .orElseThrow(() -> new ScimException(404, null, "User not found: " + id));
        String userName = asString(body.get("userName"));
        if (userName == null || userName.isBlank()) {
            throw new ScimException(400, "invalidValue", "userName is required");
        }
        userName = userName.trim();
        if (!userName.equals(user.getUsername())
                && userRepo.findByTenantIdAndUsername(tenantId, userName).isPresent()) {
            throw new ScimException(409, "uniqueness", "userName already in use: " + userName);
        }

        user.setUsername(userName);
        user.setExternalId(asString(body.get("externalId")));
        user.setDisplayName(resolveDisplayName(body, userName));
        String email = extractPrimaryEmail(body);
        if (email != null) user.setEmail(email);

        boolean targetActive = body.get("active") == null || Boolean.TRUE.equals(body.get("active"));
        applyActiveChange(tenantId, user, targetActive, actor);
        user.setLastSyncedAt(Instant.now());
        user.setUpdatedAt(Instant.now());
        UserEntity saved = userRepo.save(user);
        auditService.record(tenantId, "SCIM_USER_UPDATED", "USER", saved.getId(), actor,
                Map.of("username", saved.getUsername(), "status", saved.getStatus()));
        return toScimUser(saved);
    }

    @Transactional
    @SuppressWarnings("unchecked")
    public Map<String, Object> patchUser(UUID tenantId, UUID id, String actor, Map<String, Object> body) {
        UserEntity user = userRepo.findByIdAndTenantId(id, tenantId)
                .orElseThrow(() -> new ScimException(404, null, "User not found: " + id));
        Object opsObj = body.get("Operations");
        if (!(opsObj instanceof List<?> ops) || ops.isEmpty()) {
            throw new ScimException(400, "invalidSyntax", "Operations array is required");
        }
        for (Object item : ops) {
            if (!(item instanceof Map<?, ?> opMap)) continue;
            String op = asString(opMap.get("op"));
            String path = asString(opMap.get("path"));
            Object value = opMap.get("value");
            if (op == null) throw new ScimException(400, "invalidSyntax", "op is required");
            String normOp = op.trim().toLowerCase(Locale.ROOT);
            if (!Set.of("replace", "add", "remove").contains(normOp)) {
                throw new ScimException(400, "invalidSyntax", "Unsupported PATCH op: " + op);
            }
            if (path == null || path.isBlank()) {
                if (value instanceof Map<?, ?> valMap) {
                    applyUserAttributesMap(tenantId, user, (Map<String, Object>) valMap, actor);
                }
            } else {
                String normPath = path.trim().toLowerCase(Locale.ROOT);
                switch (normPath) {
                    case "active" -> {
                        boolean active = "remove".equals(normOp) ? false : Boolean.TRUE.equals(value);
                        applyActiveChange(tenantId, user, active, actor);
                    }
                    case "displayname" -> user.setDisplayName("remove".equals(normOp) ? user.getUsername() : asString(value));
                    case "username" -> {
                        String newName = asString(value);
                        if (newName == null || newName.isBlank()) {
                            throw new ScimException(400, "invalidValue", "userName cannot be blank");
                        }
                        if (!newName.equals(user.getUsername()) && userRepo.findByTenantIdAndUsername(tenantId, newName).isPresent()) {
                            throw new ScimException(409, "uniqueness", "userName already in use");
                        }
                        user.setUsername(newName.trim());
                    }
                    case "externalid" -> user.setExternalId("remove".equals(normOp) ? null : asString(value));
                    case "emails" -> {
                        if ("remove".equals(normOp)) user.setEmail(null);
                        else {
                            String email = extractPrimaryEmail(Map.of("emails", value));
                            if (email != null) user.setEmail(email);
                        }
                    }
                    default -> throw new ScimException(400, "invalidPath", "Unsupported PATCH path: " + path);
                }
            }
        }
        user.setLastSyncedAt(Instant.now());
        user.setUpdatedAt(Instant.now());
        UserEntity saved = userRepo.save(user);
        auditService.record(tenantId, "SCIM_USER_UPDATED", "USER", saved.getId(), actor,
                Map.of("username", saved.getUsername(), "status", saved.getStatus()));
        return toScimUser(saved);
    }

    @Transactional
    public void deleteUser(UUID tenantId, UUID id, String actor) {
        UserEntity user = userRepo.findByIdAndTenantId(id, tenantId)
                .orElseThrow(() -> new ScimException(404, null, "User not found: " + id));
        applyActiveChange(tenantId, user, false, actor);
        user.setLastSyncedAt(Instant.now());
        user.setUpdatedAt(Instant.now());
        userRepo.save(user);
        auditService.record(tenantId, "SCIM_USER_DEPROVISIONED", "USER", user.getId(), actor,
                Map.of("username", user.getUsername()));
    }

    // =========================================================================
    // SCIM GROUPS (MAPPED ONTO PULSETURACE ROLES)
    // =========================================================================
    public Map<String, Object> listGroups(UUID tenantId, String filter, int startIndex, int count) {
        List<RoleEntity> roles = roleRepo.findAll();
        List<UserEntity> tenantUsers = userRepo.findAllByTenantIdOrderByCreatedAtAsc(tenantId);
        List<Map<String, Object>> groups = new ArrayList<>();
        for (RoleEntity r : roles) {
            if (filter != null && !filter.isBlank()) {
                Matcher m = FILTER_PATTERN.matcher(filter);
                if (!m.matches() || !"displayName".equalsIgnoreCase(m.group(1))) {
                    throw new ScimException(400, "invalidFilter", "Unsupported Group filter");
                }
                if (!r.getName().equalsIgnoreCase(m.group(2))) continue;
            }
            groups.add(toScimGroup(r, tenantUsers));
        }
        return paginate(groups, startIndex, count);
    }

    public Map<String, Object> getGroup(UUID tenantId, UUID groupId) {
        RoleEntity role = roleRepo.findById(groupId)
                .orElseThrow(() -> new ScimException(404, null, "Group not found: " + groupId));
        List<UserEntity> tenantUsers = userRepo.findAllByTenantIdOrderByCreatedAtAsc(tenantId);
        return toScimGroup(role, tenantUsers);
    }

    @Transactional
    public Map<String, Object> createOrSyncGroup(UUID tenantId, String actor, Map<String, Object> body) {
        String displayName = asString(body.get("displayName"));
        if (displayName == null || displayName.isBlank()) {
            throw new ScimException(400, "invalidValue", "displayName is required");
        }
        RoleEntity role = roleRepo.findByName(displayName.trim().toUpperCase(Locale.ROOT))
                .orElseThrow(() -> new ScimException(400, "invalidValue",
                        "SCIM Group displayName must map to an existing PulseTrace role (ORG_ADMIN, OPERATOR, DEVELOPER, VIEWER)"));
        syncRoleMembers(tenantId, role, extractMemberIds(body.get("members")), actor);
        auditService.record(tenantId, "SCIM_GROUP_CREATED", "ROLE", role.getId(), actor,
                Map.of("groupName", role.getName()));
        return toScimGroup(role, userRepo.findAllByTenantIdOrderByCreatedAtAsc(tenantId));
    }

    @Transactional
    public Map<String, Object> replaceGroup(UUID tenantId, UUID groupId, String actor, Map<String, Object> body) {
        RoleEntity role = roleRepo.findById(groupId)
                .orElseThrow(() -> new ScimException(404, null, "Group not found: " + groupId));
        syncRoleMembers(tenantId, role, extractMemberIds(body.get("members")), actor);
        auditService.record(tenantId, "SCIM_GROUP_UPDATED", "ROLE", role.getId(), actor,
                Map.of("groupName", role.getName()));
        return toScimGroup(role, userRepo.findAllByTenantIdOrderByCreatedAtAsc(tenantId));
    }

    @Transactional
    public Map<String, Object> patchGroup(UUID tenantId, UUID groupId, String actor, Map<String, Object> body) {
        RoleEntity role = roleRepo.findById(groupId)
                .orElseThrow(() -> new ScimException(404, null, "Group not found: " + groupId));
        Object opsObj = body.get("Operations");
        if (!(opsObj instanceof List<?> ops) || ops.isEmpty()) {
            throw new ScimException(400, "invalidSyntax", "Operations array is required");
        }
        for (Object item : ops) {
            if (!(item instanceof Map<?, ?> opMap)) continue;
            String op = asString(opMap.get("op"));
            String path = asString(opMap.get("path"));
            if (op == null) throw new ScimException(400, "invalidSyntax", "op is required");
            String normOp = op.trim().toLowerCase(Locale.ROOT);
            if ("members".equalsIgnoreCase(path) || (path != null && path.toLowerCase(Locale.ROOT).startsWith("members"))) {
                Set<UUID> targetUserIds = extractMemberIds(opMap.get("value"));
                if ("replace".equals(normOp)) {
                    syncRoleMembers(tenantId, role, targetUserIds, actor);
                } else if ("add".equals(normOp)) {
                    for (UUID uid : targetUserIds) {
                        UserEntity u = userRepo.findByIdAndTenantId(uid, tenantId)
                                .orElseThrow(() -> new ScimException(404, null, "Member user not found: " + uid));
                        if (u.getRoles().add(role)) {
                            u.setAuthVersion(u.getAuthVersion() + 1);
                            userRepo.save(u);
                        }
                    }
                } else if ("remove".equals(normOp)) {
                    if (targetUserIds.isEmpty() && path.contains("value eq")) {
                        // Parse members[value eq "<uuid>"]
                        Matcher m = Pattern.compile("value\\s+eq\\s+\"([^\"]+)\"", Pattern.CASE_INSENSITIVE).matcher(path);
                        if (m.find()) {
                            targetUserIds.add(UUID.fromString(m.group(1)));
                        }
                    }
                    for (UUID uid : targetUserIds) {
                        UserEntity u = userRepo.findByIdAndTenantId(uid, tenantId)
                                .orElseThrow(() -> new ScimException(404, null, "Member user not found: " + uid));
                        removeRoleSafely(tenantId, u, role);
                    }
                }
            }
        }
        auditService.record(tenantId, "SCIM_GROUP_MEMBERSHIP_UPDATED", "ROLE", role.getId(), actor,
                Map.of("groupName", role.getName()));
        return toScimGroup(role, userRepo.findAllByTenantIdOrderByCreatedAtAsc(tenantId));
    }

    @Transactional
    public void deleteGroup(UUID tenantId, UUID groupId, String actor) {
        RoleEntity role = roleRepo.findById(groupId)
                .orElseThrow(() -> new ScimException(404, null, "Group not found: " + groupId));
        syncRoleMembers(tenantId, role, Set.of(), actor);
        auditService.record(tenantId, "SCIM_GROUP_DELETED", "ROLE", role.getId(), actor,
                Map.of("groupName", role.getName()));
    }

    private void syncRoleMembers(UUID tenantId, RoleEntity role, Set<UUID> desiredMemberIds, String actor) {
        List<UserEntity> tenantUsers = userRepo.findAllByTenantIdOrderByCreatedAtAsc(tenantId);
        for (UserEntity u : tenantUsers) {
            boolean hasRole = u.getRoles().stream().anyMatch(r -> r.getId().equals(role.getId()));
            boolean shouldHave = desiredMemberIds.contains(u.getId());
            if (!hasRole && shouldHave) {
                u.getRoles().add(role);
                u.setAuthVersion(u.getAuthVersion() + 1);
                userRepo.save(u);
            } else if (hasRole && !shouldHave) {
                removeRoleSafely(tenantId, u, role);
            }
        }
    }

    private void removeRoleSafely(UUID tenantId, UserEntity user, RoleEntity role) {
        if ("ORG_ADMIN".equals(role.getName()) && "ACTIVE".equalsIgnoreCase(user.getStatus())
                && userRepo.countActiveOrgAdmins(tenantId) <= 1) {
            throw new ScimException(400, "invalidValue", "Cannot remove ORG_ADMIN from the last active organization administrator");
        }
        if (user.getRoles().removeIf(r -> r.getId().equals(role.getId()))) {
            user.setAuthVersion(user.getAuthVersion() + 1);
            userRepo.save(user);
        }
    }

    private void applyUserAttributesMap(UUID tenantId, UserEntity user, Map<String, Object> attrs, String actor) {
        if (attrs.containsKey("active")) {
            applyActiveChange(tenantId, user, Boolean.TRUE.equals(attrs.get("active")), actor);
        }
        if (attrs.containsKey("displayName")) {
            user.setDisplayName(asString(attrs.get("displayName")));
        }
        if (attrs.containsKey("externalId")) {
            user.setExternalId(asString(attrs.get("externalId")));
        }
    }

    private void applyActiveChange(UUID tenantId, UserEntity user, boolean targetActive, String actor) {
        boolean currentlyActive = "ACTIVE".equalsIgnoreCase(user.getStatus());
        if (currentlyActive && !targetActive) {
            boolean isOrgAdmin = user.getRoles().stream().anyMatch(r -> "ORG_ADMIN".equals(r.getName()));
            if (isOrgAdmin && userRepo.countActiveOrgAdmins(tenantId) <= 1) {
                throw new ScimException(400, "invalidValue", "Cannot disable the last active organization administrator");
            }
            user.setStatus("DISABLED");
            user.setAuthVersion(user.getAuthVersion() + 1);
            auditService.record(tenantId, "SCIM_USER_DISABLED", "USER", user.getId(), actor,
                    Map.of("username", user.getUsername(), "authVersion", user.getAuthVersion()));
        } else if (!currentlyActive && targetActive) {
            user.setStatus("ACTIVE");
            user.setAuthVersion(user.getAuthVersion() + 1);
            auditService.record(tenantId, "SCIM_USER_ENABLED", "USER", user.getId(), actor,
                    Map.of("username", user.getUsername(), "authVersion", user.getAuthVersion()));
        }
    }

    private List<UserEntity> applyUserFilter(List<UserEntity> users, String filter) {
        if (filter == null || filter.isBlank()) {
            return users;
        }
        Matcher m = FILTER_PATTERN.matcher(filter);
        if (!m.matches()) {
            throw new ScimException(400, "invalidFilter", "Invalid or unsupported SCIM filter: " + filter);
        }
        String attr = m.group(1).toLowerCase(Locale.ROOT);
        String strVal = m.group(2);
        String boolVal = m.group(3);
        return users.stream().filter(u -> switch (attr) {
            case "username" -> strVal != null && strVal.equalsIgnoreCase(u.getUsername());
            case "externalid" -> strVal != null && strVal.equals(u.getExternalId());
            case "displayname" -> strVal != null && strVal.equalsIgnoreCase(u.getDisplayName());
            case "active" -> boolVal != null && Boolean.parseBoolean(boolVal) == "ACTIVE".equalsIgnoreCase(u.getStatus());
            default -> false;
        }).toList();
    }

    private static Map<String, Object> paginate(List<Map<String, Object>> items, int startIndex, int count) {
        int safeStart = Math.max(1, startIndex);
        int safeCount = Math.max(1, Math.min(100, count));
        int fromIdx = Math.min(safeStart - 1, items.size());
        int toIdx = Math.min(fromIdx + safeCount, items.size());
        List<Map<String, Object>> page = items.subList(fromIdx, toIdx);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("schemas", List.of(SCHEMA_LIST));
        out.put("totalResults", items.size());
        out.put("startIndex", safeStart);
        out.put("itemsPerPage", page.size());
        out.put("Resources", page);
        return out;
    }

    private Map<String, Object> toScimUser(UserEntity u) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("schemas", List.of(SCHEMA_USER));
        out.put("id", u.getId().toString());
        if (u.getExternalId() != null) out.put("externalId", u.getExternalId());
        out.put("userName", u.getUsername());
        out.put("displayName", u.getDisplayName());
        out.put("active", "ACTIVE".equalsIgnoreCase(u.getStatus()));
        if (u.getEmail() != null) {
            out.put("emails", List.of(Map.of("value", u.getEmail(), "primary", true, "type", "work")));
        }
        List<Map<String, String>> groups = u.getRoles().stream()
                .map(r -> Map.of("value", r.getId().toString(), "display", r.getName()))
                .toList();
        out.put("groups", groups);
        out.put("meta", Map.of(
                "resourceType", "User",
                "created", u.getCreatedAt().toString(),
                "lastModified", u.getUpdatedAt().toString()
        ));
        return out;
    }

    private static Map<String, Object> toScimGroup(RoleEntity role, List<UserEntity> tenantUsers) {
        List<Map<String, String>> members = tenantUsers.stream()
                .filter(u -> u.getRoles().stream().anyMatch(r -> r.getId().equals(role.getId())))
                .map(u -> Map.of("value", u.getId().toString(), "display", u.getUsername()))
                .toList();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("schemas", List.of(SCHEMA_GROUP));
        out.put("id", role.getId().toString());
        out.put("displayName", role.getName());
        out.put("members", members);
        out.put("meta", Map.of("resourceType", "Group"));
        return out;
    }

    private static Set<UUID> extractMemberIds(Object rawMembers) {
        Set<UUID> ids = new LinkedHashSet<>();
        if (rawMembers instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof Map<?, ?> m) {
                    String val = asString(m.get("value"));
                    if (val != null && !val.isBlank()) {
                        try {
                            ids.add(UUID.fromString(val.trim()));
                        } catch (IllegalArgumentException e) {
                            throw new ScimException(400, "invalidValue", "Invalid member UUID: " + val);
                        }
                    }
                }
            }
        }
        return ids;
    }

    private static String resolveDisplayName(Map<String, Object> body, String fallback) {
        String dn = asString(body.get("displayName"));
        if (dn != null && !dn.isBlank()) return dn.trim();
        if (body.get("name") instanceof Map<?, ?> nameMap) {
            String formatted = asString(nameMap.get("formatted"));
            if (formatted != null && !formatted.isBlank()) return formatted.trim();
        }
        return fallback;
    }

    private static String extractPrimaryEmail(Map<String, Object> body) {
        if (body.get("emails") instanceof List<?> list && !list.isEmpty()) {
            for (Object item : list) {
                if (item instanceof Map<?, ?> m && Boolean.TRUE.equals(m.get("primary"))) {
                    return asString(m.get("value"));
                }
            }
            if (list.get(0) instanceof Map<?, ?> first) {
                return asString(first.get("value"));
            }
        }
        return null;
    }

    private static String asString(Object o) {
        return o != null ? o.toString() : null;
    }
}
