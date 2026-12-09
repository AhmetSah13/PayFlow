package com.payflow.ledger.journal;

import static com.github.tomakehurst.wiremock.client.WireMock.serverError;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;

import com.payflow.ledger.journal.LedgerService.PaymentPosting;
import com.payflow.ledger.support.IntegrationTestBase;

class LedgerApiIntegrationTest extends IntegrationTestBase {

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private LedgerService ledger;

    @Test
    void merchantSeesOnlyOwnEntriesAndBalance() throws Exception {
        TestMerchant merchantA = activeMerchant();
        TestMerchant merchantB = activeMerchant();
        ledger.recordPayment(new PaymentPosting(UUID.randomUUID(), merchantA.merchantId(), new BigDecimal("1250.00"), "TRY"));

        mockMvc.perform(get("/api/v1/ledger/balance").with(merchantA.auth()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.merchantPayable").value(1225.00))
                .andExpect(jsonPath("$.currency").value("TRY"));
        mockMvc.perform(get("/api/v1/ledger/entries").with(merchantA.auth()))
                .andExpect(jsonPath("$.totalElements").value(3))
                .andExpect(jsonPath("$.content[0].account").value("CLEARING"))
                .andExpect(jsonPath("$.content[0].direction").value("DEBIT"));

        mockMvc.perform(get("/api/v1/ledger/balance").with(merchantB.auth()))
                .andExpect(jsonPath("$.merchantPayable").value(0.00));
        mockMvc.perform(get("/api/v1/ledger/entries").with(merchantB.auth()))
                .andExpect(jsonPath("$.totalElements").value(0));
    }

    @Test
    void ledgerApiIsReadOnly() throws Exception {
        TestMerchant merchant = activeMerchant();
        mockMvc.perform(post("/api/v1/ledger/entries").with(merchant.auth())).andExpect(status().isForbidden());
        mockMvc.perform(delete("/api/v1/ledger/entries").with(merchant.auth())).andExpect(status().isForbidden());
    }

    @Test
    void adminRoleHasNoAccessToMerchantLedger() throws Exception {
        mockMvc.perform(get("/api/v1/ledger/balance").with(jwt().authorities(new SimpleGrantedAuthority("ROLE_ADMIN"))))
                .andExpect(status().isForbidden());
    }

    @Test
    void merchantServiceFailureReturns503() throws Exception {
        MERCHANT_SERVICE.stubFor(com.github.tomakehurst.wiremock.client.WireMock.get(MERCHANT_PATH).willReturn(serverError()));

        mockMvc.perform(get("/api/v1/ledger/balance").with(new TestMerchant("t", UUID.randomUUID()).auth()))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.type").value("urn:payflow:problem:merchant-service-unavailable"));
    }
}
