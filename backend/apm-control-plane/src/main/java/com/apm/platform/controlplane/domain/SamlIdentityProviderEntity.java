package com.apm.platform.controlplane.domain;

import jakarta.persistence.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

@Entity
@Table(name = "saml_identity_providers", uniqueConstraints = {
        @UniqueConstraint(name = "uq_saml_idp_tenant_name", columnNames = {"tenant_id", "display_name"})
})
public class SamlIdentityProviderEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "tenant_id", nullable = false)
    private UUID tenantId;

    @Column(name = "registration_id", nullable = false, unique = true, length = 80)
    private String registrationId;

    @Column(name = "display_name", nullable = false, length = 160)
    private String displayName;

    @Column(name = "idp_entity_id", nullable = false, length = 512)
    private String idpEntityId;

    @Column(name = "idp_sso_url", nullable = false, length = 512)
    private String idpSsoUrl;

    @Column(name = "idp_metadata_url", length = 512)
    private String idpMetadataUrl;

    @Column(name = "idp_signing_cert_pem", nullable = false, columnDefinition = "TEXT")
    private String idpSigningCertPem;

    @Column(name = "idp_secondary_cert_pem", columnDefinition = "TEXT")
    private String idpSecondaryCertPem;

    @Column(name = "idp_cert_not_before")
    private Instant idpCertNotBefore;

    @Column(name = "idp_cert_not_after")
    private Instant idpCertNotAfter;

    @Column(name = "sp_entity_id", length = 512)
    private String spEntityId;

    @Column(name = "sp_private_key_encrypted", columnDefinition = "TEXT")
    private String spPrivateKeyEncrypted;

    @Column(name = "sp_cert_pem", columnDefinition = "TEXT")
    private String spCertPem;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "attribute_mappings", nullable = false, columnDefinition = "jsonb")
    private Map<String, String> attributeMappings = new LinkedHashMap<>();

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "role_mappings", nullable = false, columnDefinition = "jsonb")
    private Map<String, String> roleMappings = new LinkedHashMap<>();

    @Column(name = "default_role", nullable = false, length = 32)
    private String defaultRole = "VIEWER";

    @Column(name = "jit_provisioning", nullable = false)
    private boolean jitProvisioning = false;

    @Column(name = "allow_idp_initiated", nullable = false)
    private boolean allowIdpInitiated = false;

    @Column(nullable = false)
    private boolean enabled = true;

    @Column(name = "last_auth_error", columnDefinition = "TEXT")
    private String lastAuthError;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt = Instant.now();

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt = Instant.now();

    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }
    public UUID getTenantId() { return tenantId; }
    public void setTenantId(UUID tenantId) { this.tenantId = tenantId; }
    public String getRegistrationId() { return registrationId; }
    public void setRegistrationId(String registrationId) { this.registrationId = registrationId; }
    public String getDisplayName() { return displayName; }
    public void setDisplayName(String displayName) { this.displayName = displayName; }
    public String getIdpEntityId() { return idpEntityId; }
    public void setIdpEntityId(String idpEntityId) { this.idpEntityId = idpEntityId; }
    public String getIdpSsoUrl() { return idpSsoUrl; }
    public void setIdpSsoUrl(String idpSsoUrl) { this.idpSsoUrl = idpSsoUrl; }
    public String getIdpMetadataUrl() { return idpMetadataUrl; }
    public void setIdpMetadataUrl(String idpMetadataUrl) { this.idpMetadataUrl = idpMetadataUrl; }
    public String getIdpSigningCertPem() { return idpSigningCertPem; }
    public void setIdpSigningCertPem(String idpSigningCertPem) { this.idpSigningCertPem = idpSigningCertPem; }
    public String getIdpSecondaryCertPem() { return idpSecondaryCertPem; }
    public void setIdpSecondaryCertPem(String idpSecondaryCertPem) { this.idpSecondaryCertPem = idpSecondaryCertPem; }
    public Instant getIdpCertNotBefore() { return idpCertNotBefore; }
    public void setIdpCertNotBefore(Instant idpCertNotBefore) { this.idpCertNotBefore = idpCertNotBefore; }
    public Instant getIdpCertNotAfter() { return idpCertNotAfter; }
    public void setIdpCertNotAfter(Instant idpCertNotAfter) { this.idpCertNotAfter = idpCertNotAfter; }
    public String getSpEntityId() { return spEntityId; }
    public void setSpEntityId(String spEntityId) { this.spEntityId = spEntityId; }
    public String getSpPrivateKeyEncrypted() { return spPrivateKeyEncrypted; }
    public void setSpPrivateKeyEncrypted(String spPrivateKeyEncrypted) { this.spPrivateKeyEncrypted = spPrivateKeyEncrypted; }
    public String getSpCertPem() { return spCertPem; }
    public void setSpCertPem(String spCertPem) { this.spCertPem = spCertPem; }
    public Map<String, String> getAttributeMappings() { return attributeMappings; }
    public void setAttributeMappings(Map<String, String> attributeMappings) { this.attributeMappings = attributeMappings; }
    public Map<String, String> getRoleMappings() { return roleMappings; }
    public void setRoleMappings(Map<String, String> roleMappings) { this.roleMappings = roleMappings; }
    public String getDefaultRole() { return defaultRole; }
    public void setDefaultRole(String defaultRole) { this.defaultRole = defaultRole; }
    public boolean isJitProvisioning() { return jitProvisioning; }
    public void setJitProvisioning(boolean jitProvisioning) { this.jitProvisioning = jitProvisioning; }
    public boolean isAllowIdpInitiated() { return allowIdpInitiated; }
    public void setAllowIdpInitiated(boolean allowIdpInitiated) { this.allowIdpInitiated = allowIdpInitiated; }
    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }
    public String getLastAuthError() { return lastAuthError; }
    public void setLastAuthError(String lastAuthError) { this.lastAuthError = lastAuthError; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }
}
