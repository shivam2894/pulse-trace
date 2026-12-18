# PulseTrace APM — Phase 13C Implementation Report
## Enterprise Identity, SAML 2.0 SSO & SCIM 2.0 Automated Provisioning

**Date:** 2026-12-18  
**Phase:** 13C — Enterprise Identity & Automated User/Group Provisioning  
**Overall Disposition:** **PASS**  
**Branch:** `main`  
**Base HEAD:** `b780b9d` *(all changes left uncommitted per project policy)*

---

## 1. Executive Summary and Final Disposition

Phase 13C delivered enterprise **SAML 2.0 Service Provider (SP)** Single Sign-On and **SCIM 2.0** automated user/group provisioning integrated into PulseTrace's existing Spring Boot 4.2.0 / Spring Security 7.2.0 / PostgreSQL RBAC architecture.

- **Disposition:** **PASS** *(verified against live `quay.io/keycloak/keycloak:26.1.0` SAML IdP, OpenSAML 5 signed/invalid/expired/replay assertions, SCIM 2.0 RFC 7643/7644 tests, and end-to-end `active: false` immediate `authVersion` session invalidation).*

---

## 2. Initial Git Baseline and Working-Tree Preservation

- **Branch:** `main` @ `b780b9d`
- **Initial Uncommitted Entries:** `122` (all Phase 0–13B uncommitted work preserved untouched; zero `git reset`, `git clean`, commit, or push operations).

---

## 3. SAML and SCIM Architecture Decisions

- **SAML 2.0:** Used Spring Security's native `spring-security-saml2-service-provider` (`7.2.0`) with OpenSAML `5.2.3`, backed by a persistent PostgreSQL `RelyingPartyRegistrationRepository` (`PulseTraceRelyingPartyRegistrationRepository`).
- **SCIM 2.0:** Implemented a focused Spring MVC RFC 7643/7644 adapter (`ScimController` + `ScimService`) directly on top of `UserEntity`, `RoleEntity`, `TenantContext`, and `AuditService` to avoid JAX-RS/Apache SCIMple Spring Boot 4.2.0 friction and ensure atomic `authVersion` session invalidation.
- **No Competing Identity Store:** Both SAML (`authProvider = "SAML2"`) and SCIM (`authProvider = "SCIM"`) map directly onto `users`, `roles`, and `user_roles`.

---

## 4. Spring Security and OpenSAML Dependency Compatibility

- Added `org.springframework.security:spring-security-saml2-service-provider` (`7.2.0` via Spring Boot `4.2.0` BOM) in [backend/apm-control-plane/pom.xml](file:///Users/shivam/Desktop/APM_Tool/backend/apm-control-plane/pom.xml).
- Added Shibboleth release repository (`https://build.shibboleth.net/maven/releases/`) in [backend/pom.xml](file:///Users/shivam/Desktop/APM_Tool/backend/pom.xml) so OpenSAML `5.2.3` (`opensaml-saml-api`, `opensaml-saml-impl`) resolves cleanly.

---

## 5. SCIM Implementation Choice and RFC Support

Implemented in [ScimController.java](file:///Users/shivam/Desktop/APM_Tool/backend/apm-control-plane/src/main/java/com/apm/platform/controlplane/api/ScimController.java) and [ScimService.java](file:///Users/shivam/Desktop/APM_Tool/backend/apm-control-plane/src/main/java/com/apm/platform/controlplane/service/ScimService.java):
- **Endpoints:** `GET /scim/v2/ServiceProviderConfig`, `GET /scim/v2/Schemas`, `/scim/v2/Users` (`GET`, `POST`, `GET/{id}`, `PUT/{id}`, `PATCH/{id}`, `DELETE/{id}`), `/scim/v2/Groups` (`GET`, `POST`, `GET/{id}`, `PUT/{id}`, `PATCH/{id}`, `DELETE/{id}`).
- **Protocol Semantics:** `application/scim+json`, `ListResponse` pagination (`startIndex`, `itemsPerPage`, `totalResults`), safe regex-validated `eq` filtering (`userName`, `externalId`, `displayName`, `active`, `displayName` on Groups), `PatchOp` (`add`, `replace`, `remove`), and RFC 7644 `Error` responses (`400 invalidFilter`/`invalidValue`/`invalidPath`, `401`, `404`, `409 uniqueness`).
- **Scope Note:** `bulk`, `sort`, and `etag` conditional headers are advertised as `supported: false` in `ServiceProviderConfig`.

---

## 6. Database Migrations and Data Model

Added [V13__phase13c_saml_scim.sql](file:///Users/shivam/Desktop/APM_Tool/backend/apm-control-plane/src/main/resources/db/migration/V13__phase13c_saml_scim.sql):
- Extended `users` with `external_id`, `provisioning_source`, `last_synced_at`.
- Created `saml_identity_providers` (tenant-scoped `registration_id`, `idp_entity_id`, `idp_sso_url`, `idp_signing_cert_pem`, `idp_secondary_cert_pem`, certificate validity timestamps, `attribute_mappings` JSONB, `role_mappings` JSONB, `default_role`, `jit_provisioning`, `allow_idp_initiated`, `enabled`, `last_auth_error`).
- Created `scim_tokens` (tenant-scoped `token_prefix`, `CHAR(64)` SHA-256 `token_hash`, `status`, `expires_at`, `last_used_at`, `revoked_at`, `created_by`).

---

## 7. Per-Tenant IdP Configuration & 8. SAML Authentication and Security Validation

- [PulseTraceRelyingPartyRegistrationRepository.java](file:///Users/shivam/Desktop/APM_Tool/backend/apm-control-plane/src/main/java/com/apm/platform/controlplane/security/PulseTraceRelyingPartyRegistrationRepository.java) loads enabled tenant registrations with Caffeine caching (`2m` TTL) evicted immediately on update, disable, or certificate rotation.
- [PulseTraceSamlAuthenticationService.java](file:///Users/shivam/Desktop/APM_Tool/backend/apm-control-plane/src/main/java/com/apm/platform/controlplane/security/PulseTraceSamlAuthenticationService.java) wraps `OpenSaml5AuthenticationProvider` (XML signature, audience, destination, recipient, conditions/time-skew validation) and adds:
  - Assertion ID replay cache (`15m` Caffeine window).
  - Unsolicited IdP-initiated SSO guard (`allowIdpInitiated = false` by default).
  - Exact IdP `issuer` matching against `idp.getIdpEntityId()`.
- [SamlAdminService.java](file:///Users/shivam/Desktop/APM_Tool/backend/apm-control-plane/src/main/java/com/apm/platform/controlplane/service/SamlAdminService.java) supports dual-certificate overlap rotation (`keepPreviousAsSecondary`).

---

## 9. Identity Mapping, JIT Provisioning & 10. Role Mapping

- Identity lookup strictly uses `externalIssuer + externalSubject` (`UserRepository.findByExternalIssuerAndExternalSubject`) — never merges accounts by email.
- Cross-tenant issuer+subject collisions are rejected (`CROSS_TENANT_IDENTITY_CONFLICT`).
- When `jitProvisioning = false`, unprovisioned users are rejected (`JIT_DISABLED_USER_NOT_PROVISIONED`).
- Group-to-role mapping only accepts explicitly configured tenant mappings (`ORG_ADMIN`, `OPERATOR`, `DEVELOPER`, `VIEWER`), defaulting unmapped/invalid roles to `VIEWER` (never auto-escalating to `ORG_ADMIN`).

---

## 11. SCIM Users/Groups, 12. Token Security & 13. Deprovisioning / Session Invalidation

- [ScimTokenService.java](file:///Users/shivam/Desktop/APM_Tool/backend/apm-control-plane/src/main/java/com/apm/platform/controlplane/service/ScimTokenService.java) generates `pt_scim_*` tokens using `SecureRandom`, stores only SHA-256 hashes (`CHAR(64)`), shows raw tokens once at creation/rotation, and supports expiry and immediate revocation.
- [SecurityConfig.java](file:///Users/shivam/Desktop/APM_Tool/backend/apm-control-plane/src/main/java/com/apm/platform/controlplane/security/SecurityConfig.java) isolates `/scim/v2/**` on `@Order(2)` with `UnauthenticatedIpRateLimitFilter` + `ScimTokenAuthenticationFilter` (`ROLE_SCIM_PROVISIONER`).
- Setting `active: false` via `PATCH` / `PUT` / `DELETE` on `/scim/v2/Users/{id}` sets `UserEntity.status = DISABLED` and increments `authVersion`; `SessionAndTenantFilter` immediately invalidates the active HTTP session (`401 SESSION_INVALIDATED`).

---

## 14. Tenant Isolation & 15. Audit Integration

- All SAML IdP, SCIM token, SCIM User, and SCIM Group operations enforce `TenantContext.requireTenantId()` and `findByIdAndTenantId` / `findAllByTenantIdOrderByCreatedAtDesc`.
- Recorded via `AuditService`: `SAML_IDP_CREATED/UPDATED/ENABLED/DISABLED`, `SAML_CERTIFICATE_ROTATED`, `SAML_LOGIN_SUCCESS/REJECTED`, `SAML_JIT_USER_CREATED`, `SAML_ROLE_MAPPING_REJECTED`, `SCIM_TOKEN_CREATED/ROTATED/REVOKED`, `SCIM_USER_CREATED/UPDATED/DISABLED/ENABLED/DEPROVISIONED`, `SCIM_GROUP_CREATED/UPDATED/DELETED/MEMBERSHIP_UPDATED`.

---

## 16. Frontend Administration UI

- Added [IdentityPage.tsx](file:///Users/shivam/Desktop/APM_Tool/frontend/src/pages/IdentityPage.tsx) (`/identity` route in [App.tsx](file:///Users/shivam/Desktop/APM_Tool/frontend/src/App.tsx), `Enterprise Identity` sidebar item in [AppShell.tsx](file:///Users/shivam/Desktop/APM_Tool/frontend/src/components/AppShell.tsx) gated by `USER_MANAGE`).
- Updated [LoginPage.tsx](file:///Users/shivam/Desktop/APM_Tool/frontend/src/pages/LoginPage.tsx) and [AuthController.java](file:///Users/shivam/Desktop/APM_Tool/backend/apm-control-plane/src/main/java/com/apm/platform/controlplane/api/AuthController.java) to render enabled SAML providers alongside OIDC and local login.

---

## 17. Live Keycloak SAML Evidence & 18. SCIM / 19. Regression Results

- **Live Keycloak `26.1.0` SAML 2.0 Integration (`pulsetrace-saml` realm):**
  - Registered Keycloak SAML IdP via `/api/v1/identity/saml/providers` (`jitProvisioning: true`, `roleMappings: {"apm-devs": "DEVELOPER"}`).
  - Executed real SP-initiated `AuthnRequest` (`/saml2/authenticate/{regId}`) -> Keycloak login (`saml-alice` in `apm-devs`) -> signed `SAMLResponse` POST to `/login/saml2/sso/{regId}` -> `GET /api/v1/auth/me` returned:
    `{"username":"saml-alice","authenticated":true,"authProvider":"SAML2","roles":["DEVELOPER"]}`.
- **Backend Automated Tests (`Phase13CSamlAndScimTest` + Regression Suite):**
  - `Phase13CSamlAndScimTest`: `2/2 PASS` (SCIM token lifecycle, Users/Groups CRUD + PATCH + filter + conflict, cross-tenant `404`, end-to-end `active=false` `401 SESSION_INVALIDATED`, SAML SP metadata, valid signed assertion, replay rejection, bad signature rejection, expired assertion rejection, wrong issuer rejection, dual-cert rotation).
  - Full 6-suite regression run: `16/16 PASS` (`Phase13CSamlAndScimTest` 2/2, `Phase10BIdentityAndTenantTest` 3/3, `Phase10AAuditTest` 4/4, `Phase10AInternalSecurityTest` 2/2, `Phase13AOpampFleetTest` 2/2, `Phase13BExtendedDbmTest` 3/3).
- **Frontend Tests & Production Build:**
  - `IdentityPage.test.tsx` (`1/1 PASS`) + `UsersPage.test.tsx` (`2/2 PASS`) -> `3/3 PASS`.
  - `npm run build` (`tsc -b && vite build`): `PASS` (`13.47s`).

---

## 20. Performance, Security Verification & 21. Known Limitations

- Security verified: OpenSAML 5 signature/issuer/audience/recipient/expiry validation, `15m` replay cache, `CHAR(64)` SHA-256 SCIM tokens, rate-limited `/scim/v2/**`, last-active-`ORG_ADMIN` guard, and `authVersion` session invalidation.
- **Known Limitations:** SCIM `bulk`, `sort`, and `etag` conditional headers are not implemented (`supported: false` in `ServiceProviderConfig`); SAML SP-initiated AuthnRequest signing (`wantAuthnRequestsSigned=false`) uses unsigned AuthnRequests with signed IdP assertions/responses.

---

## 22. Unified Feature Inventory Updates & 23. Scope Confirmation

- Updated [unified-feature-inventory.md](file:///Users/shivam/Desktop/APM_Tool/docs/roadmap/unified-feature-inventory.md) to mark **SSO (OIDC / SAML 2.0) & SCIM 2.0** as **Implemented** *(OIDC — Phase 10B; SAML 2.0 & SCIM 2.0 — Phase 13C)*.
- **Confirmed:** Phase **13D** was **NOT** implemented.
