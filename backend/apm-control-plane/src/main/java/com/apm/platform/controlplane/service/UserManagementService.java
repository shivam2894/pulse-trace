package com.apm.platform.controlplane.service;

import com.apm.platform.controlplane.domain.ApplicationMembershipEntity;
import com.apm.platform.controlplane.domain.RoleEntity;
import com.apm.platform.controlplane.domain.UserEntity;
import com.apm.platform.controlplane.repository.ApplicationMembershipRepository;
import com.apm.platform.controlplane.repository.ApplicationRepository;
import com.apm.platform.controlplane.repository.RoleRepository;
import com.apm.platform.controlplane.repository.UserRepository;
import com.apm.platform.shared.exception.ConflictException;
import com.apm.platform.shared.exception.ResourceNotFoundException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.*;

@Service
public class UserManagementService {

    private final UserRepository userRepo;
    private final RoleRepository roleRepo;
    private final ApplicationMembershipRepository membershipRepo;
    private final ApplicationRepository appRepo;
    private final PasswordEncoder passwordEncoder;
    private final AuditService auditService;

    public UserManagementService(
            UserRepository userRepo,
            RoleRepository roleRepo,
            ApplicationMembershipRepository membershipRepo,
            ApplicationRepository appRepo,
            PasswordEncoder passwordEncoder,
            AuditService auditService
    ) {
        this.userRepo = userRepo;
        this.roleRepo = roleRepo;
        this.membershipRepo = membershipRepo;
        this.appRepo = appRepo;
        this.passwordEncoder = passwordEncoder;
        this.auditService = auditService;
    }

    public List<UserSummaryDto> listUsers(UUID tenantId) {
        return userRepo.findAllByTenantIdOrderByCreatedAtAsc(tenantId).stream()
                .map(this::toDto)
                .toList();
    }

    public UserSummaryDto getUser(UUID tenantId, UUID userId) {
        UserEntity user = userRepo.findByIdAndTenantId(userId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("USER_NOT_FOUND", "User not found"));
        return toDto(user);
    }

    @Transactional
    public UserSummaryDto createUser(UUID tenantId, String actor, CreateUserRequest req) {
        String username = req.username().trim();
        if (userRepo.findByTenantIdAndUsername(tenantId, username).isPresent()) {
            throw new ConflictException("USER_EXISTS", "User already exists: " + username);
        }
        String provider = req.authProvider() != null && !req.authProvider().isBlank()
                ? req.authProvider().trim().toUpperCase(Locale.ROOT)
                : "LOCAL";
        if ("LOCAL".equals(provider) && (req.password() == null || req.password().length() < 8)) {
            throw new IllegalArgumentException("Local users require a password of at least 8 characters");
        }

        Set<RoleEntity> resolvedRoles = resolveRoles(req.roles());
        UserEntity user = new UserEntity();
        user.setTenantId(tenantId);
        user.setUsername(username);
        user.setEmail(req.email() != null && !req.email().isBlank() ? req.email().trim() : null);
        user.setDisplayName(req.displayName() != null && !req.displayName().isBlank() ? req.displayName().trim() : username);
        user.setAuthProvider(provider);
        if ("LOCAL".equals(provider)) {
            user.setPasswordHash(passwordEncoder.encode(req.password()));
        }
        user.setStatus("ACTIVE");
        user.setRoles(resolvedRoles);
        UserEntity saved = userRepo.save(user);

        if (req.applicationIds() != null && !req.applicationIds().isEmpty()) {
            saveMemberships(tenantId, saved.getId(), req.applicationIds());
        }

        auditService.record(tenantId, "USER_CREATED", "USER", saved.getId(), actor,
                Map.of("username", saved.getUsername(), "authProvider", provider,
                        "roles", resolvedRoles.stream().map(RoleEntity::getName).sorted().toList()));
        return toDto(saved);
    }

    @Transactional
    public UserSummaryDto updateRoles(UUID tenantId, UUID userId, String actor, Set<String> roleNames) {
        UserEntity user = userRepo.findByIdAndTenantId(userId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("USER_NOT_FOUND", "User not found"));
        Set<RoleEntity> newRoles = resolveRoles(roleNames);

        boolean currentlyOrgAdmin = user.getRoles().stream().anyMatch(r -> "ORG_ADMIN".equals(r.getName()));
        boolean willBeOrgAdmin = newRoles.stream().anyMatch(r -> "ORG_ADMIN".equals(r.getName()));
        if (currentlyOrgAdmin && !willBeOrgAdmin && "ACTIVE".equalsIgnoreCase(user.getStatus())) {
            if (userRepo.countActiveOrgAdmins(tenantId) <= 1) {
                throw new IllegalArgumentException("Cannot remove ORG_ADMIN from the last active organization administrator");
            }
        }

        user.setRoles(newRoles);
        user.setAuthVersion(user.getAuthVersion() + 1);
        user.setUpdatedAt(Instant.now());
        UserEntity saved = userRepo.save(user);

        auditService.record(tenantId, "USER_ROLES_UPDATED", "USER", saved.getId(), actor,
                Map.of("username", saved.getUsername(),
                        "roles", newRoles.stream().map(RoleEntity::getName).sorted().toList()));
        return toDto(saved);
    }

    @Transactional
    public UserSummaryDto disableUser(UUID tenantId, UUID userId, String actor) {
        UserEntity user = userRepo.findByIdAndTenantId(userId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("USER_NOT_FOUND", "User not found"));
        boolean isOrgAdmin = user.getRoles().stream().anyMatch(r -> "ORG_ADMIN".equals(r.getName()));
        if (isOrgAdmin && "ACTIVE".equalsIgnoreCase(user.getStatus()) && userRepo.countActiveOrgAdmins(tenantId) <= 1) {
            throw new IllegalArgumentException("Cannot disable the last active organization administrator");
        }
        user.setStatus("DISABLED");
        user.setAuthVersion(user.getAuthVersion() + 1);
        user.setUpdatedAt(Instant.now());
        UserEntity saved = userRepo.save(user);

        auditService.record(tenantId, "USER_DISABLED", "USER", saved.getId(), actor,
                Map.of("username", saved.getUsername()));
        return toDto(saved);
    }

    @Transactional
    public UserSummaryDto enableUser(UUID tenantId, UUID userId, String actor) {
        UserEntity user = userRepo.findByIdAndTenantId(userId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("USER_NOT_FOUND", "User not found"));
        user.setStatus("ACTIVE");
        user.setAuthVersion(user.getAuthVersion() + 1);
        user.setUpdatedAt(Instant.now());
        UserEntity saved = userRepo.save(user);

        auditService.record(tenantId, "USER_ENABLED", "USER", saved.getId(), actor,
                Map.of("username", saved.getUsername()));
        return toDto(saved);
    }

    @Transactional
    public UserSummaryDto updateMemberships(UUID tenantId, UUID userId, String actor, List<UUID> applicationIds) {
        UserEntity user = userRepo.findByIdAndTenantId(userId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("USER_NOT_FOUND", "User not found"));
        membershipRepo.deleteByUserId(userId);
        membershipRepo.flush();
        if (applicationIds != null && !applicationIds.isEmpty()) {
            saveMemberships(tenantId, userId, applicationIds);
        }
        user.setAuthVersion(user.getAuthVersion() + 1);
        user.setUpdatedAt(Instant.now());
        UserEntity saved = userRepo.save(user);

        auditService.record(tenantId, "USER_MEMBERSHIPS_UPDATED", "USER", saved.getId(), actor,
                Map.of("username", saved.getUsername(), "applicationCount", applicationIds == null ? 0 : applicationIds.size()));
        return toDto(saved);
    }

    private void saveMemberships(UUID tenantId, UUID userId, List<UUID> applicationIds) {
        for (UUID appId : new LinkedHashSet<>(applicationIds)) {
            appRepo.findByIdAndTenantId(appId, tenantId)
                    .orElseThrow(() -> new ResourceNotFoundException("APPLICATION_NOT_FOUND", "Application not found: " + appId));
            ApplicationMembershipEntity m = new ApplicationMembershipEntity();
            m.setUserId(userId);
            m.setApplicationId(appId);
            m.setAccessLevel("DEVELOPER");
            membershipRepo.save(m);
        }
    }

    private Set<RoleEntity> resolveRoles(Set<String> roleNames) {
        if (roleNames == null || roleNames.isEmpty()) {
            RoleEntity viewer = roleRepo.findByName("VIEWER")
                    .orElseThrow(() -> new IllegalStateException("VIEWER role missing"));
            return Set.of(viewer);
        }
        Set<RoleEntity> result = new LinkedHashSet<>();
        for (String name : roleNames) {
            String normalized = name.trim().toUpperCase(Locale.ROOT);
            RoleEntity role = roleRepo.findByName(normalized)
                    .orElseThrow(() -> new IllegalArgumentException("Unknown role: " + name));
            result.add(role);
        }
        return result;
    }

    private UserSummaryDto toDto(UserEntity u) {
        List<String> roles = u.getRoles().stream().map(RoleEntity::getName).sorted().toList();
        List<UUID> appIds = membershipRepo.findByUserId(u.getId()).stream()
                .map(ApplicationMembershipEntity::getApplicationId)
                .toList();
        return new UserSummaryDto(
                u.getId(),
                u.getTenantId(),
                u.getUsername(),
                u.getEmail(),
                u.getDisplayName(),
                u.getAuthProvider(),
                u.getStatus(),
                roles,
                appIds,
                u.getCreatedAt(),
                u.getUpdatedAt()
        );
    }

    public record CreateUserRequest(
            String username,
            String email,
            String displayName,
            String password,
            String authProvider,
            Set<String> roles,
            List<UUID> applicationIds
    ) {}

    public record UserSummaryDto(
            UUID id,
            UUID tenantId,
            String username,
            String email,
            String displayName,
            String authProvider,
            String status,
            List<String> roles,
            List<UUID> applicationIds,
            Instant createdAt,
            Instant updatedAt
    ) {}
}
