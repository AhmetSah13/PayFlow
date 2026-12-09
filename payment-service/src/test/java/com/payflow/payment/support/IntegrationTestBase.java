package com.payflow.payment.support;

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
 * Real PostgreSQL and Kafka (Testcontainers, throwaway per test JVM) and a WireMock stand-in for Merchant Service,
 * reached through the normal Feign + LoadBalancer path via the simple discovery client (Eureka disabled).
 */
@SpringBootTest(properties = {
        "eureka.client.enabled=false",
        "spring.cloud.openfeign.client.config.merchant-service.read-timeout=500",
        // Keep the circuit closed across tests unless a test opens it explicitly.
        "resilience4j.circuitbreaker.instances.merchant-service.minimum-number-of-calls=1000",
        // Fast outbox polling and consumer retries keep asynchronous tests short.
        "payflow.outbox.poll-interval-ms=100",
        "payflow.kafka.retry.initial-interval=100ms",
        "payflow.kafka.retry.max-attempts=2",
        "logging.level.org.apache.kafka=WARN"
})
@AutoConfigureMockMvc
public abstract class IntegrationTestBase {

    protected static final String MERCHANT_PATH = "/internal/v1/merchants/current";

    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17.12-alpine");

    /** Same broker image as the Compose stack. */
    @ServiceConnection
    protected static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka:4.2.2");

    protected static final WireMockServer MERCHANT_SERVICE = new WireMockServer(wireMockConfig().dynamicPort());

    static {
        POSTGRES.start();
        KAFKA.start();
        MERCHANT_SERVICE.start();
    }

    @Autowired
    private CircuitBreakerRegistry circuitBreakerRegistry;

    @DynamicPropertySource
    static void merchantServiceLocation(DynamicPropertyRegistry registry) {
        registry.add("spring.cloud.discovery.client.simple.instances.merchant-service[0].uri",
                MERCHANT_SERVICE::baseUrl);
    }

    @AfterEach
    void resetMerchantService() {
        MERCHANT_SERVICE.resetAll();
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
