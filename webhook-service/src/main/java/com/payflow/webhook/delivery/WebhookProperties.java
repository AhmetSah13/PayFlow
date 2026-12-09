package com.payflow.webhook.delivery;

import java.net.URI;
import java.time.Duration;
import java.util.Set;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * The single, preconfigured webhook destination. Destinations are never taken from requests or events, so the
 * service cannot be pointed at arbitrary URLs (SSRF). The secret is never logged ({@link #toString()}).
 */
@ConfigurationProperties("payflow.webhook")
public record WebhookProperties(String destinationName, URI destinationUrl, String signingSecret,
        Duration connectTimeout, Duration requestTimeout, int maxAttempts, Duration initialBackoff,
        Duration maxBackoff, int batchSize) {

    static final int MIN_SECRET_LENGTH = 32;
    private static final Set<String> SCHEMES = Set.of("http", "https");

    public WebhookProperties {
        if (destinationName == null || destinationName.isBlank()) {
            throw new IllegalArgumentException("payflow.webhook.destination-name is required");
        }
        if (destinationUrl == null || !SCHEMES.contains(destinationUrl.getScheme()) || destinationUrl.getHost() == null) {
            throw new IllegalArgumentException("payflow.webhook.destination-url must be an absolute http(s) URL");
        }
        if (signingSecret == null || signingSecret.length() < MIN_SECRET_LENGTH) {
            throw new IllegalArgumentException("payflow.webhook.signing-secret (WEBHOOK_SIGNING_SECRET) must be set "
                    + "and at least " + MIN_SECRET_LENGTH + " characters long");
        }
        if (maxAttempts < 1 || batchSize < 1) {
            throw new IllegalArgumentException("payflow.webhook.max-attempts and batch-size must be positive");
        }
    }

    @Override
    public String toString() {
        return "WebhookProperties[destinationName=" + destinationName + ", destinationUrl=" + destinationUrl
                + ", signingSecret=***]";
    }
}
