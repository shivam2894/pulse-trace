package com.apm.platform.controlplane.api;

import com.apm.platform.controlplane.security.TenantContext;
import com.apm.platform.controlplane.service.AuditService;
import com.apm.platform.controlplane.service.UserManagementService;
import com.apm.platform.controlplane.service.UserManagementService.CreateUserRequest;
import com.apm.platform.controlplane.service.UserManagementService.UserSummaryDto;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Set;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/users")
@PreAuthorize("@authz.hasPermission('USER_MANAGE')")
public class UserManagementController {

    private final UserManagementService userService;

    public UserManagementController(UserManagementService userService) {
        this.userService = userService;
    }

    @GetMapping
    public List<UserSummaryDto> listUsers() {
        return userService.listUsers(TenantContext.requireTenantId());
    }

    @GetMapping("/{userId}")
    public UserSummaryDto getUser(@PathVariable UUID userId) {
        return userService.getUser(TenantContext.requireTenantId(), userId);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public UserSummaryDto createUser(@Valid @RequestBody CreateUserApiRequest req) {
        return userService.createUser(
                TenantContext.requireTenantId(),
                AuditService.currentActor(),
                new CreateUserRequest(
                        req.username(),
                        req.email(),
                        req.displayName(),
                        req.password(),
                        req.authProvider(),
                        req.roles(),
                        req.applicationIds()
                )
        );
    }

    @PutMapping("/{userId}/roles")
    public UserSummaryDto updateRoles(@PathVariable UUID userId, @Valid @RequestBody UpdateRolesRequest req) {
        return userService.updateRoles(TenantContext.requireTenantId(), userId, AuditService.currentActor(), req.roles());
    }

    @PostMapping("/{userId}/disable")
    public UserSummaryDto disableUser(@PathVariable UUID userId) {
        return userService.disableUser(TenantContext.requireTenantId(), userId, AuditService.currentActor());
    }

    @PostMapping("/{userId}/enable")
    public UserSummaryDto enableUser(@PathVariable UUID userId) {
        return userService.enableUser(TenantContext.requireTenantId(), userId, AuditService.currentActor());
    }

    @PutMapping("/{userId}/applications")
    public UserSummaryDto updateApplications(@PathVariable UUID userId, @RequestBody UpdateMembershipsRequest req) {
        return userService.updateMemberships(
                TenantContext.requireTenantId(),
                userId,
                AuditService.currentActor(),
                req.applicationIds()
        );
    }

    public record CreateUserApiRequest(
            @NotBlank String username,
            String email,
            String displayName,
            String password,
            String authProvider,
            Set<String> roles,
            List<UUID> applicationIds
    ) {}

    public record UpdateRolesRequest(@NotEmpty Set<String> roles) {}
    public record UpdateMembershipsRequest(List<UUID> applicationIds) {}
}
