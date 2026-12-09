package com.payflow.webhook.support;

import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;

import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;

import com.github.tomakehurst.wiremock.WireMockServer;

import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;

/**
 * Real PostgreSQL and Kafka (Testcontainers, throwaway per test JVM), a WireMock stand-in for Merchant Service
 * (Feign + LoadBalancer via the simple discovery client, Eureka disabled) and a WireMock webhook receiver.
 */
@SpringBootTest(properties = {
        "eureka.client.enabled=false",
        "spring.cloud.openfeign.client.config.merchant-service.read-timeout=500",
        // Keep the circuit closed across tests unless a test opens it explicitly.
        "resilience4j.circuitbreaker.instances.merchant-service.minimum-number-of-calls=1000",
        // Fast dispatching and retries keep asynchronous tests short. The secret is a synthetic test value.
        "payflow.webhook.signing-secret=" + IntegrationTestBase.SIGNING_SECRET,
        "payflow.webhook.dispatch-interval-ms=100",
        "payflow.webhook.initial-backoff=100ms",
        "payflow.webhook.max-attempts=3",
        "payflow.kafka.retry.initial-interval=100ms",
        "payflow.kafka.retry.max-attempts=2",
        "logging.level.org.apache.kafka=WARN"
})
@AutoConfigureMockMvc
public abstract class IntegrationTestBase {

    protected static final String MERCHANT_PATH = "/internal/v1/merchants/current";
    protected static final String RECEIVER_PATH = "/webhooks";
    protected static final String SIGNING_SECRET = "test-signing-secret-0123456789abcdef";

    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17.12-alpine");

    /** Same broker image as the Compose stack. */
    @ServiceConnection
    protected static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka:4.2.2");

    protected static final WireMockServer MERCHANT_SERVICE = new WireMockServer(wireMockConfig().dynamicPort());
    protected static final WireMockServer RECEIVER = new WireMockServer(wireMockConfig().dynamicPort());

    static {
        POSTGRES.start();
        KAFKA.start();
        MERCHANT_SERVICE.start();
        RECEIVER.start();
    }

    @Autowired
    private CircuitBreakerRegistry circuitBreakerRegistry;

    @DynamicPropertySource
    static void merchantServiceLocation(DynamicPropertyRegistry registry) {
        registry.add("spring.cloud.discovery.client.simple.instances.merchant-service[0].uri",
                MERCHANT_SERVICE::baseUrl);
        registry.add("payflow.webhook.destination-url", () -> RECEIVER.baseUrl() + RECEIVER_PATH);
    }

    @AfterEach
    void resetMerchantService() {
        MERCHANT_SERVICE.resetAll();
        RECEIVER.resetAll();
        circuitBreakerRegistry.circuitBreaker("merchant-service").reset();
    }

    /** A synthetic merchant: its own token, Keycloak subject and merchant id. */
    public record TestMerchant(String token, UUID merchantId) {

        public RequestPostProcessor auth() {
            return jwt().jwt(jwt -> jwt.tokenValue(token).subject("subject-" + token))
                    .authorities(new SimpleGrantedAuthority("ROLE_MERCHANT"));
        }
    }

    protected static TestMerchant merchantWithStatus(String status) {
        TestMerchant merchant = new TestMerchant("token-" + UUID.randomUUID(), UUID.randomUUID());
        MERCHANT_SERVICE.stubFor(get(MERCHANT_PATH)
                .withHeader("Authorization", equalTo("Bearer " + merchant.token()))
                .willReturn(okJson("{\"merchantId\":\"%s\",\"status\":\"%s\"}".formatted(merchant.merchantId(), status))));
        return merchant;
    }

    protected static TestMerchant activeMerchant() {
        return merchantWithStatus("ACTIVE");
    }
}
