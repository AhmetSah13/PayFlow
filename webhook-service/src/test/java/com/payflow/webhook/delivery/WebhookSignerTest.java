package com.payflow.webhook.delivery;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class WebhookSignerTest {

    @Test
    void matchesIndependentlyComputedHmacSha256() {
        // Reference value computed with: printf '%s' '<timestamp>.<body>' | openssl dgst -sha256 -hmac '<secret>'
        String signature = WebhookSigner.sign("test-signing-secret-0123456789abcdef", 1_700_000_000L,
                "{\"id\":\"00000000-0000-0000-0000-000000000001\"}");

        assertThat(signature).isEqualTo("v1=aaf4e048cd278da741fda3aaebaf71b99347412d6c0581389c8bf670e510aa82");
    }

    @Test
    void timestampAndBodyAreBothSigned() {
        String secret = "test-signing-secret-0123456789abcdef";
        String original = WebhookSigner.sign(secret, 1_700_000_000L, "{}");

        assertThat(WebhookSigner.sign(secret, 1_700_000_001L, "{}")).isNotEqualTo(original);
        assertThat(WebhookSigner.sign(secret, 1_700_000_000L, "{ }")).isNotEqualTo(original);
        assertThat(WebhookSigner.sign(secret + "x", 1_700_000_000L, "{}")).isNotEqualTo(original);
    }
}
