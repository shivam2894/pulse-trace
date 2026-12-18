package com.apm.platform.server;

import com.apm.platform.controlplane.repository.AuditEventRepository;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("pgtest")
@WithMockUser(username = "test-admin", roles = "ADMIN")
class M2ApplicationEnvironmentTest {

    private static final UUID DEFAULT_TENANT_ID = UUID.fromString("00000000-0000-0000-0000-000000000001");

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private AuditEventRepository auditEventRepository;

    @Test
    void applicationAndEnvironmentLifecycleWorksEndToEnd() throws Exception {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String svcName = "orders-svc-" + suffix;
        String envName = "stage-" + suffix;

        // 1. Create environment
        mockMvc.perform(post("/api/v1/environments").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"%s"}
                                """.formatted(envName)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.name").value(envName));

        // 2. Register application
        MvcResult created = mockMvc.perform(post("/api/v1/applications").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"Orders Service","serviceName":"%s","language":"java","environment":"default","description":"Core orders API"}
                                """.formatted(svcName)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.serviceName").value(svcName))
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.environments[0]").value("default"))
                .andReturn();

        JsonNode appNode = objectMapper.readTree(created.getResponse().getContentAsString());
        String appId = appNode.get("id").asText();

        // 3. Duplicate serviceName -> 409 Conflict
        mockMvc.perform(post("/api/v1/applications").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"Dup","serviceName":"%s","language":"java"}
                                """.formatted(svcName)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DUPLICATE_SERVICE_NAME"));

        // 4. Invalid serviceName -> 400 Bad Request with fieldErrors
        mockMvc.perform(post("/api/v1/applications").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"Bad","serviceName":"INVALID SPACE!","language":"ruby"}
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.fieldErrors").isArray());

        // 5. Associate environment + filter by environment
        mockMvc.perform(post("/api/v1/applications/{id}/environments", appId).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"environmentName":"%s"}
                                """.formatted(envName)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.environments.length()").value(2));

        mockMvc.perform(get("/api/v1/applications").param("environment", envName))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(appId));

        // 6. Update application
        mockMvc.perform(patch("/api/v1/applications/{id}", appId).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"Orders Service v2","description":"Updated"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("Orders Service v2"));

        // 7. Archive application -> excluded from default list, included when includeArchived=true
        mockMvc.perform(delete("/api/v1/applications/{id}", appId).with(csrf()))
                .andExpect(status().isNoContent());

        mockMvc.perform(get("/api/v1/applications").param("environment", envName))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));

        mockMvc.perform(get("/api/v1/applications").param("environment", envName).param("includeArchived", "true"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].status").value("ARCHIVED"));

        assertFalse(auditEventRepository.findTop50ByTenantIdOrderByCreatedAtDesc(DEFAULT_TENANT_ID).isEmpty());
    }
}
