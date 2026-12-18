package com.apm.platform.controlplane.security;

import com.apm.platform.controlplane.domain.RoleEntity;
import com.apm.platform.controlplane.domain.UserEntity;
import com.apm.platform.controlplane.repository.RoleRepository;
import com.apm.platform.controlplane.repository.UserRepository;
import com.apm.platform.controlplane.service.AuditService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.Map;
import java.util.Set;

/**
 * One-time secure bootstrap of the initial ORG_ADMIN when no users exist in the tenant.
 * Never recreates deleted admins and never logs plaintext credentials.
 */
@Component
public class BootstrapAdminInitializer implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(BootstrapAdminInitializer.class);

    private final UserRepository userRepository;
    private final RoleRepository roleRepository;
    private final PasswordEncoder passwordEncoder;
    private final AdminAuthProperties adminProps;
    private final AuditService auditService;

    public BootstrapAdminInitializer(
            UserRepository userRepository,
            RoleRepository roleRepository,
            PasswordEncoder passwordEncoder,
            AdminAuthProperties adminProps,
            AuditService auditService
    ) {
        this.userRepository = userRepository;
        this.roleRepository = roleRepository;
        this.passwordEncoder = passwordEncoder;
        this.adminProps = adminProps;
        this.auditService = auditService;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        if (userRepository.countByTenantId(AuditService.DEFAULT_TENANT_ID) > 0) {
            return;
        }
        String rawPassword = adminProps.getPassword();
        if (rawPassword == null || rawPassword.isBlank()) {
            log.warn("No users exist and APM_ADMIN_PASSWORD is not set; skipping bootstrap administrator creation.");
            return;
        }

        RoleEntity orgAdminRole = roleRepository.findByName("ORG_ADMIN")
                .orElseThrow(() -> new IllegalStateException("ORG_ADMIN role missing from database"));

        String username = (adminProps.getUsername() != null && !adminProps.getUsername().isBlank())
                ? adminProps.getUsername().trim()
                : "admin";
        UserEntity admin = new UserEntity();
        admin.setTenantId(AuditService.DEFAULT_TENANT_ID);
        admin.setUsername(username);
        admin.setEmail(adminProps.getEmail() != null && !adminProps.getEmail().isBlank() ? adminProps.getEmail().trim() : null);
        admin.setDisplayName("Organization Administrator");
        admin.setPasswordHash(passwordEncoder.encode(rawPassword));
        admin.setAuthProvider("LOCAL");
        admin.setStatus("ACTIVE");
        admin.setRoles(Set.of(orgAdminRole));

        UserEntity saved = userRepository.save(admin);
        auditService.record(
                AuditService.DEFAULT_TENANT_ID,
                "BOOTSTRAP_ADMIN_CREATED",
                "USER",
                saved.getId(),
                "system",
                AuditService.OUTCOME_SUCCESS,
                Map.of("username", saved.getUsername(), "authProvider", "LOCAL")
        );
        log.info("Bootstrapped initial ORG_ADMIN user username={} (password not logged).", saved.getUsername());
    }
}
