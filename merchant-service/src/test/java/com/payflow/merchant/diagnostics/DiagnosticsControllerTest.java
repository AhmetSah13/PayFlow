package com.payflow.merchant.diagnostics;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;

import com.payflow.merchant.config.SecurityConfig;

@WebMvcTest(DiagnosticsController.class)
@Import(SecurityConfig.class)
class DiagnosticsControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Test
    void rejectsRequestWithoutToken() throws Exception {
        mockMvc.perform(get("/api/v1/diagnostics/whoami"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void returnsIdentityForMerchant() throws Exception {
        mockMvc.perform(get("/api/v1/diagnostics/whoami")
                        .with(jwt()
                                .jwt(token -> token.subject("merchant-subject").claim("preferred_username", "merchant.demo"))
                                .authorities(new SimpleGrantedAuthority("ROLE_MERCHANT"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.service").value("merchant-service"))
                .andExpect(jsonPath("$.subject").value("merchant-subject"))
                .andExpect(jsonPath("$.username").value("merchant.demo"))
                .andExpect(jsonPath("$.authorities[0]").value("ROLE_MERCHANT"));
    }

    @Test
    void rejectsTokenWithoutPayFlowRole() throws Exception {
        mockMvc.perform(get("/api/v1/diagnostics/whoami")
                        .with(jwt().authorities(new SimpleGrantedAuthority("ROLE_SOMETHING_ELSE"))))
                .andExpect(status().isForbidden());
    }

    @Test
    void forbidsMerchantOnAdminEndpoint() throws Exception {
        mockMvc.perform(get("/api/v1/diagnostics/admin")
                        .with(jwt().authorities(new SimpleGrantedAuthority("ROLE_MERCHANT"))))
                .andExpect(status().isForbidden());
    }

    @Test
    void allowsAdminOnAdminEndpoint() throws Exception {
        mockMvc.perform(get("/api/v1/diagnostics/admin")
                        .with(jwt().authorities(new SimpleGrantedAuthority("ROLE_ADMIN"))))
                .andExpect(status().isOk());
    }
}
