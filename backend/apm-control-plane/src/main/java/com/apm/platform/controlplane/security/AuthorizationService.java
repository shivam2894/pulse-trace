package com.apm.platform.controlplane.security;

import com.apm.platform.controlplane.domain.ApplicationMembershipEntity;
import com.apm.platform.controlplane.repository.ApplicationMembershipRepository;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;

import java.util.*;

/**
 * Centralized authorization abstraction supporting PostgreSQL RBAC and application memberships,
 * designed so future OpenFGA/ReBAC integration can plug in behind this interface.
 */
@Service("authz")
public class AuthorizationService {

    private final ApplicationMembershipRepository membershipRepo;

    public AuthorizationService(ApplicationMembershipRepository membershipRepo) {
        this.membershipRepo = membershipRepo;
    }

    public boolean hasPermission(String permissionName) {
        Permission perm = Permission.valueOf(permissionName);
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated()) {
            return false;
        }
        for (GrantedAuthority authority : auth.getAuthorities()) {
            if (Permission.roleHasPermission(authority.getAuthority(), perm)) {
                return true;
            }
        }
        return false;
    }

    public boolean canAccessApplication(UUID applicationId) {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated()) {
            return false;
        }
        if (hasRole(auth, "ORG_ADMIN") || hasRole(auth, "OPERATOR") || hasRole(auth, "ADMIN")) {
            return true;
        }
        if (auth.getPrincipal() instanceof PulseTraceUserPrincipal principal) {
            List<ApplicationMembershipEntity> memberships = membershipRepo.findByUserId(principal.getUserId());
            if (memberships.isEmpty()) {
                return true;
            }
            return memberships.stream().anyMatch(m -> m.getApplicationId().equals(applicationId));
        }
        return true;
    }

    public Set<String> currentRoles() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated()) {
            return Set.of();
        }
        Set<String> roles = new LinkedHashSet<>();
        for (GrantedAuthority ga : auth.getAuthorities()) {
            String raw = ga.getAuthority();
            if (raw.startsWith("ROLE_")) {
                raw = raw.substring(5);
            }
            if ("ADMIN".equals(raw)) {
                roles.add("ORG_ADMIN");
            } else {
                roles.add(raw);
            }
        }
        return roles;
    }

    public Set<String> currentPermissions() {
        Set<String> roles = currentRoles();
        Set<String> perms = new LinkedHashSet<>();
        for (Permission p : Permission.values()) {
            for (String role : roles) {
                if (Permission.roleHasPermission(role, p)) {
                    perms.add(p.name());
                    break;
                }
            }
        }
        return perms;
    }

    private static boolean hasRole(Authentication auth, String role) {
        String target = "ROLE_" + role;
        return auth.getAuthorities().stream().anyMatch(a -> target.equals(a.getAuthority()));
    }
}
