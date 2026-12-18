package com.apm.platform.controlplane.security;

import com.apm.platform.controlplane.domain.RoleEntity;
import com.apm.platform.controlplane.domain.UserEntity;
import com.apm.platform.controlplane.repository.UserRepository;
import com.apm.platform.controlplane.service.AuditService;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.stereotype.Service;

import java.util.Set;
import java.util.stream.Collectors;

@Service
public class PulseTraceUserDetailsService implements UserDetailsService {

    private final UserRepository userRepository;

    public PulseTraceUserDetailsService(UserRepository userRepository) {
        this.userRepository = userRepository;
    }

    @Override
    public UserDetails loadUserByUsername(String username) throws UsernameNotFoundException {
        UserEntity user = userRepository.findByTenantIdAndUsername(AuditService.DEFAULT_TENANT_ID, username)
                .or(() -> userRepository.findByUsername(username))
                .orElseThrow(() -> new UsernameNotFoundException("User not found: " + username));

        if (!"LOCAL".equalsIgnoreCase(user.getAuthProvider()) || user.getPasswordHash() == null) {
            throw new UsernameNotFoundException("Local password login is not enabled for user: " + username);
        }

        Set<String> roles = user.getRoles().stream()
                .map(RoleEntity::getName)
                .collect(Collectors.toSet());

        return new PulseTraceUserPrincipal(
                user.getId(),
                user.getTenantId(),
                user.getUsername(),
                user.getDisplayName(),
                user.getPasswordHash(),
                user.getAuthProvider(),
                "ACTIVE".equalsIgnoreCase(user.getStatus()),
                user.getAuthVersion(),
                roles
        );
    }
}
