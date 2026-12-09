package com.payflow.e2e;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.notNullValue;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import io.restassured.RestAssured;
import io.restassured.config.LogConfig;
import io.restassured.http.ContentType;
import io.restassured.response.Response;
import io.restassured.specification.RequestSpecification;

/**
 * End-to-end scenarios through the public gateway with real Keycloak tokens, real Kafka and the real saga.
 * <p>
 * Preconditions: the Compose stack is running and the demo merchants are onboarded and ACTIVE
 * ({@code scripts/verify-phase2.sh} does this once). Every test creates new synthetic payments with fresh
 * idempotency keys; nothing is deleted or modified outside the new records. Asynchronous state changes are polled
 * with a bounded timeout.
 */
class PaymentFlowE2ETest {

    private static final Duration SAGA_TIMEOUT = Duration.ofSeconds(60);
    private static final Duration POLL_INTERVAL = Duration.ofSeconds(1);
    private static final String AMOUNT = "1250.00";

    private static String merchant;
    private static String merchant2;

    @BeforeAll
    static void setUp() {
        RestAssured.baseURI = E2eEnvironment.GATEWAY_URL;
        // Never print bearer tokens, even when a request is logged after a failed assertion.
        RestAssured.config = RestAssured.config().logConfig(LogConfig.logConfig().blacklistHeader("Authorization"));
        merchant = E2eEnvironment.merchantToken();
        merchant2 = E2eEnvironment.merchant2Token();
        for (String token : List.of(merchant, merchant2)) {
            int status = as(token).get("/api/v1/merchants/me").statusCode();
            assertThat(status)
                    .as("demo merchant must be onboarded and ACTIVE (run scripts/verify-phase2.sh once)")
                    .isEqualTo(200);
        }
    }

    @Test
    void rejectsRequestsWithoutAValidToken() {
        given().get("/api/v1/payments").then().statusCode(401);
        given().header("Authorization", "Bearer not-a-jwt").get("/api/v1/payments").then().statusCode(401);
        given().contentType(ContentType.JSON).header("Idempotency-Key", newKey())
                .body(paymentBody(AMOUNT, "pm_test_success"))
                .post("/api/v1/payments")
                .then().statusCode(401);
    }

    @Test
    void paymentSucceedsAfterLedgerConfirmationWithBalancedJournal() {
        String paymentId = createPayment(newKey(), paymentBody(AMOUNT, "pm_test_success"))
                .then().statusCode(202).body("status", equalTo("PENDING"))
                .extract().path("id");

        awaitPaymentStatus(paymentId, "SUCCEEDED");

        List<Map<String, Object>> entries = ledgerEntries(paymentId, null);
        assertThat(entries).hasSize(3);
        assertThat(entries).extracting(e -> e.get("account") + " " + e.get("direction") + " " + amount(e))
                .containsExactlyInAnyOrder("CLEARING DEBIT 1250.00", "MERCHANT_PAYABLE CREDIT 1225.00",
                        "PLATFORM_FEE_REVENUE CREDIT 25.00");
    }

    @Test
    void replaysAnIdenticalRequestWithTheSameIdempotencyKey() {
        String key = newKey();
        String body = paymentBody("75.50", "pm_test_success");
        Response first = createPayment(key, body);
        first.then().statusCode(202).header("Idempotent-Replayed", "false");

        createPayment(key, body).then()
                .statusCode(202)
                .header("Idempotent-Replayed", "true")
                .body("id", equalTo(first.path("id")));
    }

    @Test
    void rejectsAReusedIdempotencyKeyWithADifferentRequest() {
        String key = newKey();
        createPayment(key, paymentBody("10.00", "pm_test_success")).then().statusCode(202);

        createPayment(key, paymentBody("11.00", "pm_test_success")).then()
                .statusCode(409)
                .contentType("application/problem+json")
                .body("type", equalTo("urn:payflow:problem:idempotency-key-reused"));
    }

    @Test
    void declinedPaymentFailsWithoutALedgerJournal() {
        String paymentId = createPayment(newKey(), paymentBody(AMOUNT, "pm_test_declined"))
                .then().statusCode(202)
                .body("status", equalTo("FAILED"))
                .body("failureReason", equalTo("PAYMENT_DECLINED"))
                .extract().path("id");

        assertThat(ledgerEntries(paymentId, null)).isEmpty();
    }

    @Test
    void anotherMerchantCannotSeeThePaymentOrRefundIt() {
        String paymentId = createPayment(newKey(), paymentBody("20.00", "pm_test_success"))
                .then().statusCode(202).extract().path("id");

        as(merchant2).get("/api/v1/payments/{id}", paymentId).then().statusCode(404);
        as(merchant2).header("Idempotency-Key", newKey()).post("/api/v1/payments/{id}/refunds", paymentId)
                .then().statusCode(404);
        as(merchant).get("/api/v1/payments/{id}", paymentId).then().statusCode(200);
    }

    @Test
    void fullRefundSucceedsAndReversesTheJournal() {
        String paymentId = succeededPayment();

        String refundId = createRefund(paymentId, newKey())
                .then().statusCode(202)
                .body("status", equalTo("PENDING"))
                .body("amount", notNullValue())
                .extract().path("id");

        await().atMost(SAGA_TIMEOUT).pollInterval(POLL_INTERVAL).untilAsserted(() ->
                as(merchant).get("/api/v1/refunds/{id}", refundId).then().statusCode(200)
                        .body("status", equalTo("SUCCEEDED")));

        List<Map<String, Object>> reversal = ledgerEntries(paymentId, refundId);
        assertThat(reversal).extracting(e -> e.get("account") + " " + e.get("direction") + " " + amount(e))
                .containsExactlyInAnyOrder("CLEARING CREDIT 1250.00", "MERCHANT_PAYABLE DEBIT 1225.00",
                        "PLATFORM_FEE_REVENUE DEBIT 25.00");
    }

    @Test
    void rejectsASecondRefundOfTheSamePayment() {
        String paymentId = succeededPayment();
        createRefund(paymentId, newKey()).then().statusCode(202);

        createRefund(paymentId, newKey()).then()
                .statusCode(409)
                .body("type", equalTo("urn:payflow:problem:refund-already-exists"));
    }

    // --- helpers ---

    private static RequestSpecification as(String token) {
        return given().header("Authorization", "Bearer " + token);
    }

    private static Response createPayment(String idempotencyKey, String body) {
        return as(merchant).contentType(ContentType.JSON).header("Idempotency-Key", idempotencyKey).body(body)
                .post("/api/v1/payments");
    }

    private static Response createRefund(String paymentId, String idempotencyKey) {
        return as(merchant).header("Idempotency-Key", idempotencyKey).post("/api/v1/payments/{id}/refunds", paymentId);
    }

    private static String succeededPayment() {
        String paymentId = createPayment(newKey(), paymentBody(AMOUNT, "pm_test_success"))
                .then().statusCode(202).extract().path("id");
        awaitPaymentStatus(paymentId, "SUCCEEDED");
        return paymentId;
    }

    private static void awaitPaymentStatus(String paymentId, String status) {
        await().atMost(SAGA_TIMEOUT).pollInterval(POLL_INTERVAL).untilAsserted(() ->
                as(merchant).get("/api/v1/payments/{id}", paymentId).then().statusCode(200)
                        .body("status", equalTo(status)));
    }

    /** Newest ledger entries of the merchant that belong to the payment (and refund, or no refund if null). */
    private static List<Map<String, Object>> ledgerEntries(String paymentId, String refundId) {
        List<Map<String, Object>> entries = as(merchant).queryParam("size", 100)
                .get("/api/v1/ledger/entries")
                .then().statusCode(200)
                .extract().jsonPath().getList("content");
        return entries.stream()
                .filter(e -> paymentId.equals(e.get("paymentId")))
                .filter(e -> refundId == null ? e.get("refundId") == null : refundId.equals(e.get("refundId")))
                .toList();
    }

    private static String amount(Map<String, Object> entry) {
        return new BigDecimal(entry.get("amount").toString()).setScale(2).toPlainString();
    }

    private static String paymentBody(String amount, String paymentMethod) {
        return """
                {"amount": %s, "currency": "TRY", "paymentMethod": "%s", "description": "e2e synthetic payment"}"""
                .formatted(amount, paymentMethod);
    }

    private static String newKey() {
        return "e2e-" + UUID.randomUUID();
    }
}
