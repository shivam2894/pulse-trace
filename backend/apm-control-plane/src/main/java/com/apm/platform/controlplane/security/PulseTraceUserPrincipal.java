package com.apm.platform.controlplane.security;

import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.UserDetails;

import java.io.Serializable;
import java.util.*;

public class PulseTraceUserPrincipal implements UserDetails, Serializable {

    private final UUID userId;
    private final UUID tenantId;
    private final String username;
    private final String displayName;
    private final String passwordHash;
    private final String authProvider;
    private final boolean active;
    private final long authVersion;
    private final Set<String> roles;

    public PulseTraceUserPrincipal(
            UUID userId,
            UUID tenantId,
            String username,
            String displayName,
            String passwordHash,
            String authProvider,
            boolean active,
            long authVersion,
            Set<String> roles
    ) {
        this.userId = userId;
        this.tenantId = tenantId;
        this.username = username;
        this.displayName = displayName;
        this.passwordHash = passwordHash;
        this.authProvider = authProvider;
        this.active = active;
        this.authVersion = authVersion;
        this.roles = roles == null ? Set.of() : Set.copyOf(roles);
    }

    public UUID getUserId() { return userId; }
    public UUID getTenantId() { return tenantId; }
    public String getDisplayName() { return displayName; }
    public String getAuthProvider() { return authProvider; }
    public long getAuthVersion() { return authVersion; }
    public Set<String> getRoles() { return roles; }

    @Override
    public Collection<? extends GrantedAuthority> getAuthorities() {
        List<SimpleGrantedAuthority> auths = new ArrayList<>(roles.size() + 1);
        for (String role : roles) {
            auths.add(new SimpleGrantedAuthority("ROLE_" + role));
        }
        return auths;
    }

    @Override
    public String getPassword() { return passwordHash; }

    @Override
    public String getUsername() { return username; }

    @Override
    public boolean isAccountNonExpired() { return true; }

    @Override
    public boolean isAccountNonLocked() { return active; }

    @Override
    public boolean isCredentialsNonExpired() { return true; }

    @Override
    public boolean isEnabled() { return active; }
}
