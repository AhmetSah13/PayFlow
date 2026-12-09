package com.payflow.webhook.delivery;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.HexFormat;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * HMAC-SHA256 over {@code "<timestamp>.<raw body>"}. Binding the timestamp into the signature lets receivers
 * reject replays outside their tolerance window. Header value format: {@code v1=<lowercase hex>}.
 */
public final class WebhookSigner {

    public static final String EVENT_ID_HEADER = "PayFlow-Event-Id";
    public static final String TIMESTAMP_HEADER = "PayFlow-Timestamp";
    public static final String SIGNATURE_HEADER = "PayFlow-Signature";
    static final String VERSION_PREFIX = "v1=";
    private static final String ALGORITHM = "HmacSHA256";

    private WebhookSigner() {
    }

    public static String sign(String secret, long timestampSeconds, String body) {
        try {
            Mac mac = Mac.getInstance(ALGORITHM);
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), ALGORITHM));
            byte[] digest = mac.doFinal((timestampSeconds + "." + body).getBytes(StandardCharsets.UTF_8));
            return VERSION_PREFIX + HexFormat.of().formatHex(digest);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HMAC-SHA256 not available", e);
        }
    }
}
