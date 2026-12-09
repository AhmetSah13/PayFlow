package com.payflow.webhook.delivery;

import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;

import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;

/**
 * Sends a signed POST to the configured destination. Redirects are never followed (a 3xx counts as a failure),
 * and both the connection and the whole exchange are bounded by timeouts.
 */
@Component
class WebhookSender {

    private final WebhookProperties properties;
    private final Clock clock;
    private final HttpClient httpClient;

    WebhookSender(WebhookProperties properties, Clock clock) {
        this.properties = properties;
        this.clock = clock;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(properties.connectTimeout())
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    record Result(boolean success, Integer responseStatus, String error) {
    }

    Result send(WebhookDelivery delivery) {
        long timestamp = clock.instant().getEpochSecond();
        HttpRequest request = HttpRequest.newBuilder(properties.destinationUrl())
                .timeout(properties.requestTimeout())
                .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .header(WebhookSigner.EVENT_ID_HEADER, delivery.getEventId().toString())
                .header(WebhookSigner.TIMESTAMP_HEADER, Long.toString(timestamp))
                .header(WebhookSigner.SIGNATURE_HEADER,
                        WebhookSigner.sign(properties.signingSecret(), timestamp, delivery.getPayload()))
                .POST(HttpRequest.BodyPublishers.ofString(delivery.getPayload(), StandardCharsets.UTF_8))
                .build();
        try {
            int status = httpClient.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
            return status >= 200 && status < 300
                    ? new Result(true, status, null)
                    : new Result(false, status, "HTTP " + status);
        } catch (HttpTimeoutException e) {
            return new Result(false, null, "Timeout");
        } catch (IOException e) {
            return new Result(false, null, "Connection error: " + e.getClass().getSimpleName());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new Result(false, null, "Interrupted");
        }
    }
}
