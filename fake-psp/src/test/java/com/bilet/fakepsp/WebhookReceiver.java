package com.bilet.fakepsp;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.function.Function;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import com.sun.net.httpserver.HttpServer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

final class WebhookReceiver implements AutoCloseable {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final HttpServer server;
    private final CopyOnWriteArrayList<ReceivedWebhook> received = new CopyOnWriteArrayList<>();
    private volatile Function<ReceivedWebhook, Integer> responder = ignored -> 200;

    WebhookReceiver() throws IOException {
        this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        this.server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        this.server.createContext("/api/v1/psp/webhooks", exchange -> {
            long receivedNanos = System.nanoTime();
            byte[] bodyBytes = exchange.getRequestBody().readAllBytes();
            String rawBody = new String(bodyBytes, StandardCharsets.UTF_8);
            String signature = exchange.getRequestHeaders().getFirst("Psp-Signature");
            JsonNode json = JSON.readTree(rawBody);
            ReceivedWebhook event = new ReceivedWebhook(
                    rawBody,
                    signature,
                    json.path("eventId").asString(),
                    json.path("type").asString(),
                    json.path("merchantReference").asString(),
                    json.path("paymentId").asString(),
                    json.path("amountMinor").asLong(),
                    json.path("occurredAt").asString(),
                    receivedNanos);
            received.add(event);
            int status = responder.apply(event);
            exchange.sendResponseHeaders(status, -1);
            exchange.close();
        });
        this.server.start();
    }

    String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/api/v1/psp/webhooks";
    }

    void reset() {
        received.clear();
        responder = ignored -> 200;
    }

    void onWebhook(Function<ReceivedWebhook, Integer> responder) {
        this.responder = responder;
    }

    List<ReceivedWebhook> all() {
        return List.copyOf(received);
    }

    List<ReceivedWebhook> forReference(String merchantReference) {
        return received.stream()
                .filter(w -> merchantReference.equals(w.merchantReference()))
                .toList();
    }

    static long parseTimestamp(String signatureHeader) {
        for (String part : signatureHeader.split(",")) {
            if (part.startsWith("t=")) {
                return Long.parseLong(part.substring(2));
            }
        }
        throw new IllegalArgumentException("Missing t= in header: " + signatureHeader);
    }

    static String parseV1(String signatureHeader) {
        for (String part : signatureHeader.split(",")) {
            if (part.startsWith("v1=")) {
                return part.substring(3);
            }
        }
        throw new IllegalArgumentException("Missing v1= in header: " + signatureHeader);
    }

    static boolean verifyHmac(String secret, String rawBody, String signatureHeader) {
        if (signatureHeader == null) {
            return false;
        }
        long t = parseTimestamp(signatureHeader);
        String actual = parseV1(signatureHeader);
        String expected = expectedHmac(secret, t, rawBody);
        return MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                actual.getBytes(StandardCharsets.UTF_8));
    }

    static String expectedHmac(String secret, long timestamp, String rawBody) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] digest = mac.doFinal((timestamp + "." + rawBody).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public void close() {
        server.stop(0);
    }

    record ReceivedWebhook(
            String rawBody,
            String signatureHeader,
            String eventId,
            String type,
            String merchantReference,
            String paymentId,
            long amountMinor,
            String occurredAt,
            long receivedNanos) {}
}
