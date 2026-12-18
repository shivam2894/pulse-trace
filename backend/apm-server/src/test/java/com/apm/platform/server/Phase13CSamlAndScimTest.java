package com.apm.platform.server;

import com.apm.platform.controlplane.domain.RoleEntity;
import com.apm.platform.controlplane.domain.TenantEntity;
import com.apm.platform.controlplane.domain.UserEntity;
import com.apm.platform.controlplane.repository.RoleRepository;
import com.apm.platform.controlplane.repository.TenantRepository;
import com.apm.platform.controlplane.repository.UserRepository;
import com.apm.platform.controlplane.service.AuditService;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.operator.ContentSigner;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.junit.jupiter.api.Test;
import org.opensaml.core.config.InitializationService;
import org.opensaml.core.xml.config.XMLObjectProviderRegistrySupport;
import org.opensaml.core.xml.schema.XSString;
import org.opensaml.core.xml.schema.impl.XSStringBuilder;
import org.opensaml.saml.common.SAMLVersion;
import org.opensaml.saml.saml2.core.*;
import org.opensaml.saml.saml2.core.impl.*;
import org.opensaml.security.x509.BasicX509Credential;
import org.opensaml.xmlsec.signature.Signature;
import org.opensaml.xmlsec.signature.impl.SignatureBuilder;
import org.opensaml.xmlsec.signature.support.SignatureConstants;
import org.opensaml.xmlsec.signature.support.Signer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;
import java.io.StringWriter;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.cert.X509Certificate;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("pgtest")
class Phase13CSamlAndScimTest {

    static {
        try {
            InitializationService.initialize();
        } catch (Exception ignored) {
        }
    }

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private TenantRepository tenantRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private RoleRepository roleRepository;
    @Autowired private PasswordEncoder passwordEncoder;

    private record CertBundle(KeyPair keyPair, X509Certificate cert, String pem) {}

    private CertBundle generateSelfSignedCert(String cn) throws Exception {
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("RSA");
        kpg.initialize(2048);
        KeyPair kp = kpg.generateKeyPair();
        Instant now = Instant.now();
        JcaX509v3CertificateBuilder builder = new JcaX509v3CertificateBuilder(
                new X500Name("CN=" + cn),
                BigInteger.valueOf(System.nanoTime()),
                Date.from(now.minus(1, ChronoUnit.HOURS)),
                Date.from(now.plus(365, ChronoUnit.DAYS)),
                new X500Name("CN=" + cn),
                kp.getPublic()
        );
        ContentSigner signer = new JcaContentSignerBuilder("SHA256WithRSA").build(kp.getPrivate());
        X509Certificate cert = new JcaX509CertificateConverter().getCertificate(builder.build(signer));
        String b64 = Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.US_ASCII)).encodeToString(cert.getEncoded());
        String pem = "-----BEGIN CERTIFICATE-----\n" + b64 + "\n-----END CERTIFICATE-----";
        return new CertBundle(kp, cert, pem);
    }

    private MockHttpSession loginAs(String username, String password) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"" + username + "\",\"password\":\"" + password + "\"}"))
                .andExpect(status().isOk())
                .andReturn();
        return (MockHttpSession) res.getRequest().getSession(false);
    }

    private UserEntity createTenantUser(TenantEntity tenant, String username, String roleName, String rawPassword) {
        RoleEntity role = roleRepository.findByName(roleName).orElseThrow();
        UserEntity user = new UserEntity();
        user.setTenantId(tenant.getId());
        user.setUsername(username);
        user.setEmail(username + "@pulsetrace.test");
        user.setDisplayName(username);
        user.setPasswordHash(passwordEncoder.encode(rawPassword));
        user.setAuthProvider("LOCAL");
        user.setStatus("ACTIVE");
        user.setRoles(Set.of(role));
        return userRepository.save(user);
    }

    @Test
    void scimTokenLifecycleUsersGroupsPatchFilteringAndImmediateSessionInvalidation() throws Exception {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        TenantEntity tenantA = tenantRepository.findBySlug("default").orElseThrow();
        String adminA = "p13c-admin-a-" + suffix;
        createTenantUser(tenantA, adminA, "ORG_ADMIN", "Pass1234!");

        TenantEntity tenantB = new TenantEntity();
        tenantB.setSlug("p13c-tb-" + suffix);
        tenantB.setName("P13C Tenant B " + suffix);
        tenantB = tenantRepository.save(tenantB);
        String adminB = "p13c-admin-b-" + suffix;
        createTenantUser(tenantB, adminB, "ORG_ADMIN", "Pass1234!");

        MockHttpSession sessionAdminA = loginAs(adminA, "Pass1234!");
        MockHttpSession sessionAdminB = loginAs(adminB, "Pass1234!");

        // Create SCIM bearer token for Tenant A
        MvcResult tokRes = mockMvc.perform(post("/api/v1/identity/scim/tokens").session(sessionAdminA).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"scim-test-" + suffix + "\",\"expiresInDays\":30}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.rawToken").isNotEmpty())
                .andReturn();
        JsonNode tokJson = objectMapper.readTree(tokRes.getResponse().getContentAsString());
        String tokenId = tokJson.get("token").get("id").asText();
        String rawScimToken = tokJson.get("rawToken").asText();

        // Missing or invalid SCIM token -> 401 SCIM error
        mockMvc.perform(get("/scim/v2/Users"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value("401"));
        mockMvc.perform(get("/scim/v2/Users").header("Authorization", "Bearer pt_scim_invalid"))
                .andExpect(status().isUnauthorized());

        // ServiceProviderConfig & Schemas
        mockMvc.perform(get("/scim/v2/ServiceProviderConfig").header("Authorization", "Bearer " + rawScimToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.patch.supported").value(true));
        mockMvc.perform(get("/scim/v2/Schemas").header("Authorization", "Bearer " + rawScimToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalResults").value(2));

        // Create local user in Tenant A and log in to obtain active session
        String targetUsername = "p13c-deprov-" + suffix;
        UserEntity targetUser = createTenantUser(tenantA, targetUsername, "VIEWER", "Pass1234!");
        MockHttpSession targetUserSession = loginAs(targetUsername, "Pass1234!");
        mockMvc.perform(get("/api/v1/auth/me").session(targetUserSession))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.authenticated").value(true));

        // SCIM filter userName eq "..."
        mockMvc.perform(get("/scim/v2/Users")
                        .param("filter", "userName eq \"" + targetUsername + "\"")
                        .header("Authorization", "Bearer " + rawScimToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalResults").value(1))
                .andExpect(jsonPath("$.Resources[0].id").value(targetUser.getId().toString()));

        // Invalid SCIM filter -> 400 invalidFilter
        mockMvc.perform(get("/scim/v2/Users")
                        .param("filter", "username invalidOp foo")
                        .header("Authorization", "Bearer " + rawScimToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.scimType").value("invalidFilter"));

        // SCIM Groups list & PATCH add member to DEVELOPER
        MvcResult grpListRes = mockMvc.perform(get("/scim/v2/Groups")
                        .param("filter", "displayName eq \"DEVELOPER\"")
                        .header("Authorization", "Bearer " + rawScimToken))
                .andExpect(status().isOk())
                .andReturn();
        String devGroupId = objectMapper.readTree(grpListRes.getResponse().getContentAsString())
                .get("Resources").get(0).get("id").asText();

        mockMvc.perform(patch("/scim/v2/Groups/" + devGroupId)
                        .header("Authorization", "Bearer " + rawScimToken)
                        .contentType("application/scim+json")
                        .content("""
                                {
                                  "schemas": ["urn:ietf:params:scim:api:messages:2.0:PatchOp"],
                                  "Operations": [{"op":"add","path":"members","value":[{"value":"%s"}]}]
                                }
                                """.formatted(targetUser.getId())))
                .andExpect(status().isOk());

        // SCIM Create User + Duplicate conflict (409)
        String scimUser = "scim-u-" + suffix;
        mockMvc.perform(post("/scim/v2/Users")
                        .header("Authorization", "Bearer " + rawScimToken)
                        .contentType("application/scim+json")
                        .content("""
                                {"userName":"%s","externalId":"ext-%s","displayName":"SCIM User","emails":[{"value":"%s@corp.test","primary":true}],"active":true}
                                """.formatted(scimUser, suffix, scimUser)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.userName").value(scimUser));

        mockMvc.perform(post("/scim/v2/Users")
                        .header("Authorization", "Bearer " + rawScimToken)
                        .contentType("application/scim+json")
                        .content("{\"userName\":\"" + scimUser + "\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.scimType").value("uniqueness"));

        // Tenant B cannot access Tenant A's SCIM token or Tenant A's user via SCIM
        mockMvc.perform(post("/api/v1/identity/scim/tokens/" + tokenId + "/revoke").session(sessionAdminB).with(csrf()))
                .andExpect(status().isNotFound());
        MvcResult tokBRes = mockMvc.perform(post("/api/v1/identity/scim/tokens").session(sessionAdminB).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"scim-b-" + suffix + "\"}"))
                .andExpect(status().isCreated())
                .andReturn();
        String rawTokenB = objectMapper.readTree(tokBRes.getResponse().getContentAsString()).get("rawToken").asText();
        mockMvc.perform(get("/scim/v2/Users/" + targetUser.getId()).header("Authorization", "Bearer " + rawTokenB))
                .andExpect(status().isNotFound());

        // MANDATORY END-TO-END DEPROVISIONING: PATCH active=false -> immediate session invalidation
        mockMvc.perform(patch("/scim/v2/Users/" + targetUser.getId())
                        .header("Authorization", "Bearer " + rawScimToken)
                        .contentType("application/scim+json")
                        .content("""
                                {
                                  "schemas": ["urn:ietf:params:scim:api:messages:2.0:PatchOp"],
                                  "Operations": [{"op":"replace","path":"active","value":false}]
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.active").value(false));

        // Existing session MUST be immediately invalidated on next request!
        mockMvc.perform(get("/api/v1/auth/me").session(targetUserSession))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("SESSION_INVALIDATED"));

        // New login MUST also be rejected
        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"" + targetUsername + "\",\"password\":\"Pass1234!\"}"))
                .andExpect(status().isUnauthorized());

        // Token rotation invalidates old token, revocation rejects new token
        MvcResult rotRes = mockMvc.perform(post("/api/v1/identity/scim/tokens/" + tokenId + "/rotate").session(sessionAdminA).with(csrf()))
                .andExpect(status().isOk())
                .andReturn();
        String rotatedToken = objectMapper.readTree(rotRes.getResponse().getContentAsString()).get("rawToken").asText();
        mockMvc.perform(get("/scim/v2/Users").header("Authorization", "Bearer " + rawScimToken))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/scim/v2/Users").header("Authorization", "Bearer " + rotatedToken))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/v1/identity/scim/tokens/" + tokenId + "/revoke").session(sessionAdminA).with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REVOKED"));
        mockMvc.perform(get("/scim/v2/Users").header("Authorization", "Bearer " + rotatedToken))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void samlPerTenantConfigMetadataSignatureReplayJitAndRoleMapping() throws Exception {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        TenantEntity tenantA = tenantRepository.findBySlug("default").orElseThrow();
        String adminA = "p13c-saml-a-" + suffix;
        createTenantUser(tenantA, adminA, "ORG_ADMIN", "Pass1234!");

        TenantEntity tenantB = new TenantEntity();
        tenantB.setSlug("p13c-saml-tb-" + suffix);
        tenantB.setName("P13C SAML B " + suffix);
        tenantB = tenantRepository.save(tenantB);
        String adminB = "p13c-saml-b-" + suffix;
        createTenantUser(tenantB, adminB, "ORG_ADMIN", "Pass1234!");

        MockHttpSession sessionA = loginAs(adminA, "Pass1234!");
        MockHttpSession sessionB = loginAs(adminB, "Pass1234!");

        CertBundle idpCertA = generateSelfSignedCert("idp-a-" + suffix);
        CertBundle wrongCert = generateSelfSignedCert("rogue-idp-" + suffix);
        String idpEntityId = "https://idp-a.example.com/" + suffix;

        // Create SAML IdP for Tenant A (allowIdpInitiated=true for direct signed POST test)
        MvcResult createRes = mockMvc.perform(post("/api/v1/identity/saml/providers").session(sessionA).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "displayName": "Corp SAML %s",
                                  "idpEntityId": "%s",
                                  "idpSsoUrl": "https://idp-a.example.com/sso",
                                  "idpSigningCertPem": %s,
                                  "roleMappings": {"apm-devs": "DEVELOPER"},
                                  "defaultRole": "VIEWER",
                                  "jitProvisioning": true,
                                  "allowIdpInitiated": true,
                                  "enabled": true
                                }
                                """.formatted(suffix, idpEntityId, objectMapper.writeValueAsString(idpCertA.pem()))))
                .andExpect(status().isCreated())
                .andReturn();
        JsonNode idpJson = objectMapper.readTree(createRes.getResponse().getContentAsString());
        String idpId = idpJson.get("id").asText();
        String regId = idpJson.get("registrationId").asText();

        // Tenant B cannot delete or update Tenant A's SAML IdP (404)
        mockMvc.perform(delete("/api/v1/identity/saml/providers/" + idpId).session(sessionB).with(csrf()))
                .andExpect(status().isNotFound());

        // SP metadata endpoint returns valid SAML2 EntityDescriptor
        mockMvc.perform(get("http://localhost/saml2/service-provider-metadata/" + regId))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("EntityDescriptor")));

        // AuthnRequest initiation redirects to IdP SSO URL
        mockMvc.perform(get("http://localhost/saml2/authenticate/" + regId))
                .andExpect(status().is3xxRedirection())
                .andExpect(header().string("Location", org.hamcrest.Matchers.startsWith("https://idp-a.example.com/sso")));

        String acsUrl = "http://localhost/login/saml2/sso/" + regId;
        String spEntityId = "http://localhost/saml2/service-provider-metadata/" + regId;

        // 1. Valid signed SAML response -> JIT provisions user with DEVELOPER role
        String validSamlB64 = buildSignedSamlResponse(
                idpCertA, idpEntityId, spEntityId, acsUrl,
                "saml-subj-" + suffix, "alice." + suffix + "@corp.test", "apm-devs",
                Instant.now().plus(5, ChronoUnit.MINUTES), "assert-valid-" + suffix);

        MvcResult ssoRes = mockMvc.perform(post(acsUrl).param("SAMLResponse", validSamlB64))
                .andExpect(status().is3xxRedirection())
                .andReturn();
        MockHttpSession samlSession = (MockHttpSession) ssoRes.getRequest().getSession(false);
        assertNotNull(samlSession);
        mockMvc.perform(get("/api/v1/auth/me").session(samlSession))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.authenticated").value(true))
                .andExpect(jsonPath("$.authProvider").value("SAML2"))
                .andExpect(jsonPath("$.roles[0]").value("DEVELOPER"));

        // 2. Assertion replay with same assertion ID -> rejected (redirect with authError=saml_failed)
        mockMvc.perform(post(acsUrl).param("SAMLResponse", validSamlB64))
                .andExpect(status().is3xxRedirection())
                .andExpect(header().string("Location", org.hamcrest.Matchers.containsString("authError=saml_failed")));

        // 3. Invalid signature (signed by wrong cert) -> rejected
        String badSigB64 = buildSignedSamlResponse(
                wrongCert, idpEntityId, spEntityId, acsUrl,
                "saml-subj-2-" + suffix, "bob@corp.test", "apm-devs",
                Instant.now().plus(5, ChronoUnit.MINUTES), "assert-badsig-" + suffix);
        mockMvc.perform(post(acsUrl).param("SAMLResponse", badSigB64))
                .andExpect(status().is3xxRedirection())
                .andExpect(header().string("Location", org.hamcrest.Matchers.containsString("authError=saml_failed")));

        // 4. Expired assertion -> rejected
        String expiredB64 = buildSignedSamlResponse(
                idpCertA, idpEntityId, spEntityId, acsUrl,
                "saml-subj-3-" + suffix, "exp@corp.test", "apm-devs",
                Instant.now().minus(10, ChronoUnit.MINUTES), "assert-exp-" + suffix);
        mockMvc.perform(post(acsUrl).param("SAMLResponse", expiredB64))
                .andExpect(status().is3xxRedirection())
                .andExpect(header().string("Location", org.hamcrest.Matchers.containsString("authError=saml_failed")));

        // 5. Wrong issuer -> rejected
        String wrongIssuerB64 = buildSignedSamlResponse(
                idpCertA, "https://wrong-issuer.example.com", spEntityId, acsUrl,
                "saml-subj-4-" + suffix, "wi@corp.test", "apm-devs",
                Instant.now().plus(5, ChronoUnit.MINUTES), "assert-wi-" + suffix);
        mockMvc.perform(post(acsUrl).param("SAMLResponse", wrongIssuerB64))
                .andExpect(status().is3xxRedirection())
                .andExpect(header().string("Location", org.hamcrest.Matchers.containsString("authError=saml_failed")));

        // 6. Certificate rotation with secondary overlap keeps old cert valid
        CertBundle rotatedCert = generateSelfSignedCert("idp-a-rotated-" + suffix);
        mockMvc.perform(post("/api/v1/identity/saml/providers/" + idpId + "/rotate-certificate")
                        .session(sessionA).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"newSigningCertPem\":" + objectMapper.writeValueAsString(rotatedCert.pem()) + ",\"keepPreviousAsSecondary\":true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.hasSecondaryCert").value(true));

        String rotatedSamlB64 = buildSignedSamlResponse(
                rotatedCert, idpEntityId, spEntityId, acsUrl,
                "saml-subj-" + suffix, "alice." + suffix + "@corp.test", "apm-devs",
                Instant.now().plus(5, ChronoUnit.MINUTES), "assert-rot-" + suffix);
        mockMvc.perform(post(acsUrl).param("SAMLResponse", rotatedSamlB64))
                .andExpect(status().is3xxRedirection())
                .andExpect(header().string("Location", org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("authError"))));
    }

    private String buildSignedSamlResponse(
            CertBundle certBundle,
            String issuerStr,
            String audienceStr,
            String recipientUrl,
            String subjectNameId,
            String email,
            String group,
            Instant notOnOrAfter,
            String assertionId) throws Exception {
        Instant now = Instant.now();

        Response response = new ResponseBuilder().buildObject();
        response.setID("resp-" + UUID.randomUUID());
        response.setVersion(SAMLVersion.VERSION_20);
        response.setIssueInstant(now);
        response.setDestination(recipientUrl);

        Issuer respIssuer = new IssuerBuilder().buildObject();
        respIssuer.setValue(issuerStr);
        response.setIssuer(respIssuer);

        Status status = new StatusBuilder().buildObject();
        StatusCode code = new StatusCodeBuilder().buildObject();
        code.setValue(StatusCode.SUCCESS);
        status.setStatusCode(code);
        response.setStatus(status);

        Assertion assertion = new AssertionBuilder().buildObject();
        assertion.setID(assertionId);
        assertion.setVersion(SAMLVersion.VERSION_20);
        assertion.setIssueInstant(now);

        Issuer assertIssuer = new IssuerBuilder().buildObject();
        assertIssuer.setValue(issuerStr);
        assertion.setIssuer(assertIssuer);

        Subject subject = new SubjectBuilder().buildObject();
        NameID nameId = new NameIDBuilder().buildObject();
        nameId.setValue(subjectNameId);
        subject.setNameID(nameId);
        SubjectConfirmation sc = new SubjectConfirmationBuilder().buildObject();
        sc.setMethod(SubjectConfirmation.METHOD_BEARER);
        SubjectConfirmationData scd = new SubjectConfirmationDataBuilder().buildObject();
        scd.setRecipient(recipientUrl);
        scd.setNotOnOrAfter(notOnOrAfter);
        sc.setSubjectConfirmationData(scd);
        subject.getSubjectConfirmations().add(sc);
        assertion.setSubject(subject);

        Conditions conditions = new ConditionsBuilder().buildObject();
        conditions.setNotBefore(now.minus(5, ChronoUnit.MINUTES));
        conditions.setNotOnOrAfter(notOnOrAfter);
        AudienceRestriction ar = new AudienceRestrictionBuilder().buildObject();
        Audience aud = new AudienceBuilder().buildObject();
        aud.setURI(audienceStr);
        ar.getAudiences().add(aud);
        conditions.getAudienceRestrictions().add(ar);
        assertion.setConditions(conditions);

        AuthnStatement authn = new AuthnStatementBuilder().buildObject();
        authn.setAuthnInstant(now);
        AuthnContext ac = new AuthnContextBuilder().buildObject();
        AuthnContextClassRef accr = new AuthnContextClassRefBuilder().buildObject();
        accr.setURI(AuthnContext.PPT_AUTHN_CTX);
        ac.setAuthnContextClassRef(accr);
        authn.setAuthnContext(ac);
        assertion.getAuthnStatements().add(authn);

        AttributeStatement attrStmt = new AttributeStatementBuilder().buildObject();
        attrStmt.getAttributes().add(buildAttr("email", email));
        attrStmt.getAttributes().add(buildAttr("groups", group));
        assertion.getAttributeStatements().add(attrStmt);

        BasicX509Credential cred = new BasicX509Credential(certBundle.cert(), certBundle.keyPair().getPrivate());
        Signature sig = new SignatureBuilder().buildObject();
        sig.setSigningCredential(cred);
        sig.setSignatureAlgorithm(SignatureConstants.ALGO_ID_SIGNATURE_RSA_SHA256);
        sig.setCanonicalizationAlgorithm(SignatureConstants.ALGO_ID_C14N_EXCL_OMIT_COMMENTS);
        assertion.setSignature(sig);

        response.getAssertions().add(assertion);

        var marshaller = XMLObjectProviderRegistrySupport.getMarshallerFactory().getMarshaller(response);
        var elem = marshaller.marshall(response);
        Signer.signObject(sig);

        StringWriter sw = new StringWriter();
        TransformerFactory.newInstance().newTransformer().transform(new DOMSource(elem), new StreamResult(sw));
        return Base64.getEncoder().encodeToString(sw.toString().getBytes(StandardCharsets.UTF_8));
    }

    private static Attribute buildAttr(String name, String val) {
        Attribute a = new AttributeBuilder().buildObject();
        a.setName(name);
        XSString xs = new XSStringBuilder().buildObject(AttributeValue.DEFAULT_ELEMENT_NAME, XSString.TYPE_NAME);
        xs.setValue(val);
        a.getAttributeValues().add(xs);
        return a;
    }
}
