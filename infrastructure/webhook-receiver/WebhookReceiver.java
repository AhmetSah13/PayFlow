import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Local demo webhook receiver for PayFlow (single file, JDK only; run with {@code java WebhookReceiver.java}).
 * <p>
 * POST /webhooks verifies, in this order: required headers, timestamp within the tolerance window, HMAC-SHA256
 * signature over {@code "<timestamp>.<raw body>"} compared in constant time, and that the {@code PayFlow-Event-Id}
 * header equals the {@code id} in the signed body. Invalid requests get 400/401. A repeated event id is
 * acknowledged (200) but not processed again. GET /events lists accepted event ids (for smoke tests), GET /health
 * is the health check. Received events are kept in memory only. The secret is never printed.
 */
public final class WebhookReceiver {

    private static final long TOLERANCE_SECONDS = 300;
    private static final int MAX_BODY_BYTES = 64 * 1024;
    private static final Pattern BODY_ID = Pattern.compile("^\\{\"id\":\"([0-9a-fA-F-]{36})\"");

    private final byte[] secret;
    private final Set<String> processed = ConcurrentHashMap.newKeySet();
    private final List<String> acceptedOrder = new ArrayList<>();

    private WebhookReceiver(String secret) {
        this.secret = secret.getBytes(StandardCharsets.UTF_8);
    }

    public static void main(String[] args) throws IOException {
        String secret = System.getenv("WEBHOOK_SIGNING_SECRET");
        if (secret == null || secret.length() < 32) {
            System.err.println("WEBHOOK_SIGNING_SECRET must be set (at least 32 characters)");
            System.exit(1);
        }
        int port = Integer.parseInt(System.getenv().getOrDefault("PORT", "9000"));
        WebhookReceiver receiver = new WebhookReceiver(secret);
        HttpServer server = HttpServer.create(new InetSocketAddress(port), 0);
        server.createContext("/webhooks", receiver::handleWebhook);
        server.createContext("/events", receiver::handleEvents);
        server.createContext("/health", exchange -> respond(exchange, 200, "UP"));
        server.setExecutor(Executors.newFixedThreadPool(4));
        server.start();
        System.out.println("Webhook receiver listening on port " + port);
    }

    private void handleWebhook(HttpExchange exchange) throws IOException {
        if (!"POST".equals(exchange.getRequestMethod())) {
            respond(exchange, 405, "method not allowed");
            return;
        }
        String eventId = exchange.getRequestHeaders().getFirst("PayFlow-Event-Id");
        String timestamp = exchange.getRequestHeaders().getFirst("PayFlow-Timestamp");
        String signature = exchange.getRequestHeaders().getFirst("PayFlow-Signature");
        byte[] rawBody = readBody(exchange.getRequestBody());
        if (eventId == null || timestamp == null || signature == null || rawBody == null) {
            reject(exchange, 400, eventId, "missing headers or body too large");
            return;
        }
        long sentAt;
        try {
            sentAt = Long.parseLong(timestamp);
        } catch (NumberFormatException e) {
            reject(exchange, 400, eventId, "invalid timestamp");
            return;
        }
        if (Math.abs(Instant.now().getEpochSecond() - sentAt) > TOLERANCE_SECONDS) {
            reject(exchange, 401, eventId, "timestamp outside tolerance");
            return;
        }
        byte[] expected = ("v1=" + hmacHex(timestamp, rawBody)).getBytes(StandardCharsets.UTF_8);
        if (!MessageDigest.isEqual(expected, signature.getBytes(StandardCharsets.UTF_8))) {
            reject(exchange, 401, eventId, "invalid signature");
            return;
        }
        Matcher id = BODY_ID.matcher(new String(rawBody, StandardCharsets.UTF_8));
        if (!id.find() || !id.group(1).equals(eventId)) {
            reject(exchange, 400, eventId, "event id header does not match signed body");
            return;
        }
        if (!processed.add(eventId)) {
            System.out.println("DUPLICATE event " + eventId + " acknowledged, not processed again");
            respond(exchange, 200, "duplicate");
            return;
        }
        synchronized (acceptedOrder) {
            acceptedOrder.add(eventId);
        }
        System.out.println("ACCEPTED event " + eventId + " " + new String(rawBody, StandardCharsets.UTF_8));
        respond(exchange, 200, "ok");
    }

    private void handleEvents(HttpExchange exchange) throws IOException {
        synchronized (acceptedOrder) {
            respond(exchange, 200, String.join("\n", acceptedOrder));
        }
    }

    private String hmacHex(String timestamp, byte[] body) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            mac.update((timestamp + ".").getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(mac.doFinal(body));
        } catch (Exception e) {
            throw new IllegalStateException("HMAC-SHA256 not available", e);
        }
    }

    private static byte[] readBody(InputStream in) throws IOException {
        byte[] body = in.readNBytes(MAX_BODY_BYTES + 1);
        return body.length > MAX_BODY_BYTES ? null : body;
    }

    private static void reject(HttpExchange exchange, int status, String eventId, String reason) throws IOException {
        System.out.println("REJECTED event " + eventId + ": " + reason);
        respond(exchange, status, reason);
    }

    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "text/plain; charset=utf-8");
        exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
        if (bytes.length > 0) {
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        }
        exchange.close();
    }
}
