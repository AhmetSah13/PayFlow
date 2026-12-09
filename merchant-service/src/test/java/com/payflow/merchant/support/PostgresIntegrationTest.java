package com.payflow.merchant.support;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * Starts one throwaway PostgreSQL container per test JVM (isolated from the Compose development
 * database). Flyway migrations and Hibernate schema validation run against it exactly as in production.
 */
@SpringBootTest
@TestPropertySource(properties = "eureka.client.enabled=false")
public abstract class PostgresIntegrationTest {

    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17.12-alpine");

    static {
        POSTGRES.start();
    }
}
