package com.apm.platform.server;

import com.apm.platform.controlplane.domain.ApplicationEntity;
import com.apm.platform.controlplane.domain.ApplicationStatus;
import com.apm.platform.controlplane.repository.ApplicationRepository;
import com.apm.platform.controlplane.repository.EnvironmentRepository;
import com.apm.platform.controlplane.repository.TenantRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.context.ActiveProfiles;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@ActiveProfiles("pgtest")
class M1SchemaAndRepositoryTest {

    private static final UUID DEFAULT_TENANT_ID = UUID.fromString("00000000-0000-0000-0000-000000000001");

    @Autowired
    private TenantRepository tenantRepository;

    @Autowired
    private EnvironmentRepository environmentRepository;

    @Autowired
    private ApplicationRepository applicationRepository;

    @Test
    void defaultTenantAndEnvironmentSeededByV2() {
        assertTrue(tenantRepository.findBySlug("default").isPresent());
        assertTrue(environmentRepository.findByTenantIdAndName(DEFAULT_TENANT_ID, "default").isPresent());
    }

    @Test
    void applicationUniqueServiceNameConstraintEnforced() {
        String svc = "m1-test-svc-" + UUID.randomUUID().toString().substring(0, 8);
        ApplicationEntity a1 = new ApplicationEntity();
        a1.setTenantId(DEFAULT_TENANT_ID);
        a1.setName("M1 Test App");
        a1.setServiceName(svc);
        a1.setLanguage("java");
        a1.setStatus(ApplicationStatus.ACTIVE);
        applicationRepository.saveAndFlush(a1);

        ApplicationEntity a2 = new ApplicationEntity();
        a2.setTenantId(DEFAULT_TENANT_ID);
        a2.setName("Duplicate App");
        a2.setServiceName(svc);
        a2.setLanguage("java");

        assertThrows(DataIntegrityViolationException.class, () -> applicationRepository.saveAndFlush(a2));
    }
}
