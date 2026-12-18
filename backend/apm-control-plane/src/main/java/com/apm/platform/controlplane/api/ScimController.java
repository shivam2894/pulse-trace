package com.apm.platform.controlplane.api;

import com.apm.platform.controlplane.security.TenantContext;
import com.apm.platform.controlplane.service.AuditService;
import com.apm.platform.controlplane.service.ScimService;
import com.apm.platform.controlplane.service.ScimService.ScimException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping(value = "/scim/v2", produces = {"application/scim+json", "application/json"})
public class ScimController {

    private final ScimService scimService;

    public ScimController(ScimService scimService) {
        this.scimService = scimService;
    }

    @GetMapping("/ServiceProviderConfig")
    public Map<String, Object> serviceProviderConfig() {
        Map<String, Object> cfg = new LinkedHashMap<>();
        cfg.put("schemas", List.of("urn:ietf:params:scim:schemas:core:2.0:ServiceProviderConfig"));
        cfg.put("patch", Map.of("supported", true));
        cfg.put("bulk", Map.of("supported", false, "maxOperations", 0, "maxPayloadSize", 0));
        cfg.put("filter", Map.of("supported", true, "maxResults", 100));
        cfg.put("changePassword", Map.of("supported", false));
        cfg.put("sort", Map.of("supported", false));
        cfg.put("etag", Map.of("supported", false));
        cfg.put("authenticationSchemes", List.of(Map.of(
                "type", "oauthbearertoken",
                "name", "OAuth Bearer Token",
                "description", "Authentication scheme using tenant-scoped SCIM Bearer Token"
        )));
        return cfg;
    }

    @GetMapping("/Schemas")
    public Map<String, Object> schemas() {
        return Map.of(
                "schemas", List.of(ScimService.SCHEMA_LIST),
                "totalResults", 2,
                "Resources", List.of(
                        Map.of("id", ScimService.SCHEMA_USER, "name", "User", "description", "PulseTrace SCIM User"),
                        Map.of("id", ScimService.SCHEMA_GROUP, "name", "Group", "description", "PulseTrace SCIM Role Group")
                )
        );
    }

    @GetMapping("/Users")
    public Map<String, Object> listUsers(
            @RequestParam(required = false) String filter,
            @RequestParam(defaultValue = "1") int startIndex,
            @RequestParam(defaultValue = "50") int count) {
        return scimService.listUsers(TenantContext.requireTenantId(), filter, startIndex, count);
    }

    @GetMapping("/Users/{id}")
    public Map<String, Object> getUser(@PathVariable UUID id) {
        return scimService.getUser(TenantContext.requireTenantId(), id);
    }

    @PostMapping("/Users")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> createUser(@RequestBody Map<String, Object> body) {
        return scimService.createUser(TenantContext.requireTenantId(), AuditService.currentActor(), body);
    }

    @PutMapping("/Users/{id}")
    public Map<String, Object> replaceUser(@PathVariable UUID id, @RequestBody Map<String, Object> body) {
        return scimService.replaceUser(TenantContext.requireTenantId(), id, AuditService.currentActor(), body);
    }

    @PatchMapping("/Users/{id}")
    public Map<String, Object> patchUser(@PathVariable UUID id, @RequestBody Map<String, Object> body) {
        return scimService.patchUser(TenantContext.requireTenantId(), id, AuditService.currentActor(), body);
    }

    @DeleteMapping("/Users/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteUser(@PathVariable UUID id) {
        scimService.deleteUser(TenantContext.requireTenantId(), id, AuditService.currentActor());
    }

    @GetMapping("/Groups")
    public Map<String, Object> listGroups(
            @RequestParam(required = false) String filter,
            @RequestParam(defaultValue = "1") int startIndex,
            @RequestParam(defaultValue = "50") int count) {
        return scimService.listGroups(TenantContext.requireTenantId(), filter, startIndex, count);
    }

    @GetMapping("/Groups/{id}")
    public Map<String, Object> getGroup(@PathVariable UUID id) {
        return scimService.getGroup(TenantContext.requireTenantId(), id);
    }

    @PostMapping("/Groups")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> createGroup(@RequestBody Map<String, Object> body) {
        return scimService.createOrSyncGroup(TenantContext.requireTenantId(), AuditService.currentActor(), body);
    }

    @PutMapping("/Groups/{id}")
    public Map<String, Object> replaceGroup(@PathVariable UUID id, @RequestBody Map<String, Object> body) {
        return scimService.replaceGroup(TenantContext.requireTenantId(), id, AuditService.currentActor(), body);
    }

    @PatchMapping("/Groups/{id}")
    public Map<String, Object> patchGroup(@PathVariable UUID id, @RequestBody Map<String, Object> body) {
        return scimService.patchGroup(TenantContext.requireTenantId(), id, AuditService.currentActor(), body);
    }

    @DeleteMapping("/Groups/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteGroup(@PathVariable UUID id) {
        scimService.deleteGroup(TenantContext.requireTenantId(), id, AuditService.currentActor());
    }

    @ExceptionHandler(ScimException.class)
    public ResponseEntity<Map<String, Object>> handleScimError(ScimException ex) {
        Map<String, Object> err = new LinkedHashMap<>();
        err.put("schemas", List.of(ScimService.SCHEMA_ERROR));
        err.put("status", String.valueOf(ex.getStatus()));
        if (ex.getScimType() != null) err.put("scimType", ex.getScimType());
        err.put("detail", ex.getMessage());
        return ResponseEntity.status(ex.getStatus()).body(err);
    }
}
