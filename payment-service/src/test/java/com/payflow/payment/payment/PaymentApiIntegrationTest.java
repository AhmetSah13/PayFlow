package com.payflow.payment.payment;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.notFound;
import static com.github.tomakehurst.wiremock.client.WireMock.serverError;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Pageable;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.jayway.jsonpath.JsonPath;
import com.payflow.payment.provider.AuthorizationStatus;
import com.payflow.payment.provider.SimulatedAuthorizationRepository;
import com.payflow.payment.support.IntegrationTestBase;

import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;

class PaymentApiIntegrationTest extends IntegrationTestBase {

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private PaymentRepository payments;
    @Autowired
    private SimulatedAuthorizationRepository authorizations;
    @Autowired
    private CircuitBreakerRegistry circuitBreakerRegistry;

    @Test
    void successfulAuthorizationKeepsPaymentPendingUntilLedgerConfirmation() throws Exception {
        TestMerchant merchant = activeMerchant();

        String body = mockMvc.perform(createPayment("1250.00", "pm_test_success", key()).with(merchant.auth()))
                .andExpect(status().isAccepted())
                .andExpect(header().string("Idempotent-Replayed", "false"))
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.amount").value(1250.00))
                .andExpect(jsonPath("$.currency").value("TRY"))
                .andExpect(jsonPath("$.merchantId").value(merchant.merchantId().toString()))
                .andReturn().getResponse().getContentAsString();

        UUID paymentId = UUID.fromString(JsonPath.read(body, "$.id"));
        assertThat(authorizations.findByPaymentId(paymentId)).get()
                .extracting(a -> a.getStatus()).isEqualTo(AuthorizationStatus.AUTHORIZED);
        // The caller's own token was forwarded to Merchant Service.
        MERCHANT_SERVICE.verify(getRequestedFor(urlEqualTo(MERCHANT_PATH))
                .withHeader("Authorization", equalTo("Bearer " + merchant.token())));
    }

    @Test
    void declinedPaymentFailsImmediately() throws Exception {
        mockMvc.perform(createPayment("99.90", "pm_test_declined", key()).with(activeMerchant().auth()))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("FAILED"))
                .andExpect(jsonPath("$.failureReason").value("PAYMENT_DECLINED"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "-5.00", "10.001", "1000000.01"})
    void rejectsInvalidAmounts(String amount) throws Exception {
        mockMvc.perform(createPayment(amount, "pm_test_success", key()).with(activeMerchant().auth()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.type").value("urn:payflow:problem:validation-failed"))
                .andExpect(jsonPath("$.errors.amount").exists());
    }

    @Test
    void rejectsForeignCurrencyAndRealLookingCardData() throws Exception {
        mockMvc.perform(post("/api/v1/payments").with(activeMerchant().auth())
                        .header("Idempotency-Key", key())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\": 10, \"currency\": \"USD\", \"paymentMethod\": \"4111111111111111\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.currency").exists())
                .andExpect(jsonPath("$.errors.paymentMethod").exists());
    }

    @Test
    void requiresIdempotencyKey() throws Exception {
        mockMvc.perform(post("/api/v1/payments").with(activeMerchant().auth())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(paymentJson("10.00", "pm_test_success")))
                .andExpect(status().isBadRequest());
    }

    @Test
    void repeatedRequestReturnsTheExistingPayment() throws Exception {
        TestMerchant merchant = activeMerchant();
        String key = key();

        String first = mockMvc.perform(createPayment("500.00", "pm_test_success", key).with(merchant.auth()))
                .andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString();
        // Same amount written differently is the same request.
        String second = mockMvc.perform(createPayment("500", "pm_test_success", key).with(merchant.auth()))
                .andExpect(status().isAccepted())
                .andExpect(header().string("Idempotent-Replayed", "true"))
                .andReturn().getResponse().getContentAsString();

        assertThat((String) JsonPath.read(second, "$.id")).isEqualTo(JsonPath.read(first, "$.id"));
        assertThat(payments.findByMerchantId(merchant.merchantId(), Pageable.unpaged()).getTotalElements()).isEqualTo(1);
    }

    @Test
    void reusingKeyWithDifferentPayloadIsConflict() throws Exception {
        TestMerchant merchant = activeMerchant();
        String key = key();
        mockMvc.perform(createPayment("500.00", "pm_test_success", key).with(merchant.auth()))
                .andExpect(status().isAccepted());

        mockMvc.perform(createPayment("501.00", "pm_test_success", key).with(merchant.auth()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.type").value("urn:payflow:problem:idempotency-key-reused"));
    }

    @Test
    void merchantsCannotSeeEachOthersPaymentsAndKeysAreMerchantScoped() throws Exception {
        TestMerchant merchantA = activeMerchant();
        TestMerchant merchantB = activeMerchant();
        String sharedKey = key();

        String body = mockMvc.perform(createPayment("10.00", "pm_test_success", sharedKey).with(merchantA.auth()))
                .andReturn().getResponse().getContentAsString();
        String paymentOfA = JsonPath.read(body, "$.id");

        mockMvc.perform(get("/api/v1/payments/{id}", paymentOfA).with(merchantB.auth()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.type").value("urn:payflow:problem:payment-not-found"));
        mockMvc.perform(get("/api/v1/payments").with(merchantB.auth()))
                .andExpect(jsonPath("$.totalElements").value(0));
        mockMvc.perform(get("/api/v1/payments/{id}", paymentOfA).with(merchantA.auth()))
                .andExpect(status().isOk());

        // The same key used by another merchant is an independent operation.
        mockMvc.perform(createPayment("20.00", "pm_test_success", sharedKey).with(merchantB.auth()))
                .andExpect(status().isAccepted())
                .andExpect(header().string("Idempotent-Replayed", "false"));
    }

    @Test
    void listsOwnPaymentsNewestFirstWithPagination() throws Exception {
        TestMerchant merchant = activeMerchant();
        for (String amount : new String[] {"1.00", "2.00", "3.00"}) {
            mockMvc.perform(createPayment(amount, "pm_test_success", key()).with(merchant.auth()));
        }

        mockMvc.perform(get("/api/v1/payments?page=0&size=2").with(merchant.auth()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(3))
                .andExpect(jsonPath("$.totalPages").value(2))
                .andExpect(jsonPath("$.content[0].amount").value(3.00));
    }

    @Test
    void suspendedMerchantCannotCreatePayments() throws Exception {
        TestMerchant merchant = merchantWithStatus("SUSPENDED");

        mockMvc.perform(createPayment("10.00", "pm_test_success", key()).with(merchant.auth()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.type").value("urn:payflow:problem:merchant-not-active"));
        assertThat(payments.findByMerchantId(merchant.merchantId(), Pageable.unpaged()).getTotalElements()).isZero();
    }

    @Test
    void unregisteredIdentityIsRejected() throws Exception {
        TestMerchant unknown = new TestMerchant("token-unknown", UUID.randomUUID());
        MERCHANT_SERVICE.stubFor(com.github.tomakehurst.wiremock.client.WireMock.get(MERCHANT_PATH).willReturn(notFound()));

        mockMvc.perform(createPayment("10.00", "pm_test_success", key()).with(unknown.auth()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.type").value("urn:payflow:problem:merchant-not-registered"));
    }

    @Test
    void merchantServiceErrorReturns503() throws Exception {
        MERCHANT_SERVICE.stubFor(com.github.tomakehurst.wiremock.client.WireMock.get(MERCHANT_PATH).willReturn(serverError()));

        mockMvc.perform(createPayment("10.00", "pm_test_success", key()).with(new TestMerchant("t", UUID.randomUUID()).auth()))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.type").value("urn:payflow:problem:merchant-service-unavailable"));
    }

    @Test
    void merchantServiceTimeoutReturns503() throws Exception {
        MERCHANT_SERVICE.stubFor(com.github.tomakehurst.wiremock.client.WireMock.get(MERCHANT_PATH)
                .willReturn(aResponse().withFixedDelay(1500).withHeader("Content-Type", "application/json")
                        .withBody("{\"merchantId\":\"%s\",\"status\":\"ACTIVE\"}".formatted(UUID.randomUUID()))));

        long start = System.nanoTime();
        mockMvc.perform(createPayment("10.00", "pm_test_success", key()).with(new TestMerchant("t", UUID.randomUUID()).auth()))
                .andExpect(status().isServiceUnavailable());
        // Bounded by the 500 ms read timeout, not by the 1.5 s delay.
        assertThat((System.nanoTime() - start) / 1_000_000).isLessThan(1400);
    }

    @Test
    void openCircuitFailsFastWithoutCallingMerchantService() throws Exception {
        TestMerchant merchant = activeMerchant();
        circuitBreakerRegistry.circuitBreaker("merchant-service").transitionToOpenState();

        mockMvc.perform(createPayment("10.00", "pm_test_success", key()).with(merchant.auth()))
                .andExpect(status().isServiceUnavailable());
        MERCHANT_SERVICE.verify(0, getRequestedFor(urlEqualTo(MERCHANT_PATH)));
    }

    @Test
    void adminCannotUseMerchantPaymentApi() throws Exception {
        mockMvc.perform(get("/api/v1/payments").with(jwt().authorities(new SimpleGrantedAuthority("ROLE_ADMIN"))))
                .andExpect(status().isForbidden());
    }

    private static MockHttpServletRequestBuilder createPayment(String amount, String token, String key) {
        return post("/api/v1/payments")
                .header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON)
                .content(paymentJson(amount, token));
    }

    private static String paymentJson(String amount, String token) {
        return "{\"amount\": %s, \"currency\": \"TRY\", \"paymentMethod\": \"%s\"}".formatted(amount, token);
    }

    private static String key() {
        return "key-" + UUID.randomUUID();
    }
}
