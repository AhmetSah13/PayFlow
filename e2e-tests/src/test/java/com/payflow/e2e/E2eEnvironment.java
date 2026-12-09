package com.payflow.e2e;

import static io.restassured.RestAssured.given;

import io.restassured.http.ContentType;

/**
 * Connection settings and Keycloak tokens for the running Compose stack. Everything comes from environment
 * variables (normally loaded from {@code .env} by {@code scripts/run-e2e-tests.sh}); no credential is stored in
 * source control.
 */
final class E2eEnvironment {

    static final String GATEWAY_URL = env("PAYFLOW_GATEWAY_URL", "http://localhost:8080");
    static final String TOKEN_URL = env("PAYFLOW_TOKEN_URL",
            "http://localhost:8180/realms/payflow/protocol/openid-connect/token");
    private static final String CLIENT_ID = "payflow-dev-cli";

    private E2eEnvironment() {
    }

    static String merchantToken() {
        return token("merchant.demo", requiredEnv("PAYFLOW_DEMO_MERCHANT_PASSWORD"));
    }

    static String merchant2Token() {
        return token("merchant2.demo", requiredEnv("PAYFLOW_DEMO_MERCHANT2_PASSWORD"));
    }

    /** Password grant of the local development client (synthetic demo users only). */
    private static String token(String username, String password) {
        return given()
                .contentType(ContentType.URLENC)
                .formParam("grant_type", "password")
                .formParam("client_id", CLIENT_ID)
                .formParam("username", username)
                .formParam("password", password)
                .when()
                .post(TOKEN_URL)
                .then()
                .statusCode(200)
                .extract()
                .path("access_token");
    }

    private static String env(String name, String defaultValue) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? defaultValue : value;
    }

    private static String requiredEnv(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(name + " is not set; run the suite with scripts/run-e2e-tests.sh");
        }
        return value;
    }
}
