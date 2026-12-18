package com.apm.platform.controlplane.api;

import com.apm.platform.controlplane.security.TenantContext;

import com.apm.platform.controlplane.api.dto.ApplicationDtos.CreateEnvironmentRequest;
import com.apm.platform.controlplane.api.dto.ApplicationDtos.EnvironmentResponse;
import com.apm.platform.controlplane.service.AuditService;
import com.apm.platform.controlplane.service.EnvironmentService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;
import java.util.List;

@RestController
@RequestMapping("/api/v1/environments")
public class EnvironmentController {

    private final EnvironmentService environmentService;

    public EnvironmentController(EnvironmentService environmentService) {
        this.environmentService = environmentService;
    }

    @GetMapping
    public List<EnvironmentResponse> list() {
        return environmentService.listEnvironments(TenantContext.requireTenantId());
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public EnvironmentResponse create(@Valid @RequestBody CreateEnvironmentRequest req, Principal principal) {
        String actor = principal != null ? principal.getName() : "admin";
        return environmentService.createEnvironment(TenantContext.requireTenantId(), req, actor);
    }
}
