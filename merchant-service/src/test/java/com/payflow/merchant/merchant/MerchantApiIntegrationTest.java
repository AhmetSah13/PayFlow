package com.payflow.merchant.merchant;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import com.jayway.jsonpath.JsonPath;
import com.payflow.merchant.support.PostgresIntegrationTest;

@AutoConfigureMockMvc
class MerchantApiIntegrationTest extends PostgresIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Test
    void adminCreatesMerchantAndMerchantSeesOwnProfile() throws Exception {
        String subject = UUID.randomUUID().toString();

        mockMvc.perform(createMerchant("Acme Store", subject).with(admin()))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.keycloakSubject").value(subject));

        mockMvc.perform(get("/api/v1/merchants/me").with(merchant(subject)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("Acme Store"));
    }

    @Test
    void merchantCannotCreateMerchants() throws Exception {
        mockMvc.perform(createMerchant("Sneaky", UUID.randomUUID().toString()).with(merchant(UUID.randomUUID().toString())))
                .andExpect(status().isForbidden());
    }

    @Test
    void rejectsSecondMerchantForSameIdentity() throws Exception {
        String subject = UUID.randomUUID().toString();
        mockMvc.perform(createMerchant("First", subject).with(admin())).andExpect(status().isCreated());

        mockMvc.perform(createMerchant("Second", subject).with(admin()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.type").value("urn:payflow:problem:merchant-subject-already-mapped"));
    }

    @Test
    void rejectsInvalidCreateRequestWithProblemDetails() throws Exception {
        mockMvc.perform(post("/api/v1/merchants").with(admin())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name": " ", "keycloakSubject": "not-a-uuid"}
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.type").value("urn:payflow:problem:validation-failed"))
                .andExpect(jsonPath("$.errors.name").exists())
                .andExpect(jsonPath("$.errors.keycloakSubject").exists());
    }

    @Test
    void unmappedIdentityGetsNotRegistered() throws Exception {
        mockMvc.perform(get("/api/v1/merchants/me").with(merchant(UUID.randomUUID().toString())))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.type").value("urn:payflow:problem:merchant-not-registered"));
    }

    @Test
    void suspensionIsVisibleToInternalVerification() throws Exception {
        String subject = UUID.randomUUID().toString();
        String id = createAndReturnId("Soon Suspended", subject);

        mockMvc.perform(patch("/api/v1/merchants/{id}/status", id).with(admin())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\": \"SUSPENDED\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUSPENDED"));

        mockMvc.perform(get("/internal/v1/merchants/current").with(merchant(subject)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.merchantId").value(id))
                .andExpect(jsonPath("$.status").value("SUSPENDED"));
    }

    @Test
    void merchantCannotChangeStatus() throws Exception {
        String subject = UUID.randomUUID().toString();
        String id = createAndReturnId("Self Service", subject);

        mockMvc.perform(patch("/api/v1/merchants/{id}/status", id).with(merchant(subject))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\": \"ACTIVE\"}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void internalVerificationResolvesOnlyTheCallersOwnMerchant() throws Exception {
        String subjectA = UUID.randomUUID().toString();
        String subjectB = UUID.randomUUID().toString();
        String idA = createAndReturnId("Merchant A", subjectA);
        String idB = createAndReturnId("Merchant B", subjectB);

        mockMvc.perform(get("/internal/v1/merchants/current").with(merchant(subjectA)))
                .andExpect(jsonPath("$.merchantId").value(idA));
        mockMvc.perform(get("/internal/v1/merchants/current").with(merchant(subjectB)))
                .andExpect(jsonPath("$.merchantId").value(idB));
        mockMvc.perform(get("/internal/v1/merchants/current").with(admin()))
                .andExpect(status().isForbidden());
    }

    @Test
    void adminListsMerchantsWithPagination() throws Exception {
        createAndReturnId("Listed", UUID.randomUUID().toString());

        mockMvc.perform(get("/api/v1/merchants?page=0&size=1").with(admin()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.size").value(1))
                .andExpect(jsonPath("$.content.length()").value(1));

        mockMvc.perform(get("/api/v1/merchants?size=500").with(admin()))
                .andExpect(status().isBadRequest());
    }

    private String createAndReturnId(String name, String subject) throws Exception {
        String body = mockMvc.perform(createMerchant(name, subject).with(admin()))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return JsonPath.read(body, "$.id");
    }

    private static org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder createMerchant(
            String name, String subject) {
        return post("/api/v1/merchants")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\": \"%s\", \"keycloakSubject\": \"%s\"}".formatted(name, subject));
    }

    private static RequestPostProcessor admin() {
        return jwt().jwt(token -> token.subject(UUID.randomUUID().toString()))
                .authorities(new SimpleGrantedAuthority("ROLE_ADMIN"));
    }

    private static RequestPostProcessor merchant(String subject) {
        return jwt().jwt(token -> token.subject(subject))
                .authorities(new SimpleGrantedAuthority("ROLE_MERCHANT"));
    }
}
