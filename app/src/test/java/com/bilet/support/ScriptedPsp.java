package com.bilet.support;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.awaitility.Awaitility;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

public final class ScriptedPsp implements AutoCloseable {

    private final HttpServer server;
    private final JsonMapper mapper = JsonMapper.builder().build();
    private final PspWebhookSender webhookSender = new PspWebhookSender(mapper);
    private final Map<String, PspBehavior.PaymentRecord> payments = new ConcurrentHashMap<>();
    private final Map<String, PspBehavior.RefundRecord> refunds = new ConcurrentHashMap<>();
    private final Queue<PspBehavior> paymentQueue = new ConcurrentLinkedQueue<>();
    private final AtomicReference<PspBehavior> defaultPayment = new AtomicReference<>(PspBehavior.capture());
    private final Queue<String> refundScript = new ConcurrentLinkedQueue<>();
    private final AtomicReference<String> defaultRefund = new AtomicReference<>("OK");
    private final AtomicReference<String> cancelMode = new AtomicReference<>("NORMAL");
    private final AtomicReference<Duration> cancelDelay = new AtomicReference<>(Duration.ZERO);
    private final AtomicReference<CountDownLatch> hangLatch = new AtomicReference<>(new CountDownLatch(1));
    private final Map<String, AtomicInteger> endpointCalls = new ConcurrentHashMap<>();
    private final Map<String, AtomicInteger> refCalls = new ConcurrentHashMap<>();
    private final AtomicInteger inFlight = new AtomicInteger(), inFlightCancels = new AtomicInteger(), maxConcurrentCancels = new AtomicInteger();
    private final AtomicLong capturedTotal = new AtomicLong(), refundedTotal = new AtomicLong();
    private volatile Consumer<String> onPaymentRequest;
    private volatile String webhookUrl, webhookSecret = TestContainers.WEBHOOK_SECRET;
    private volatile Clock webhookClock = Clock.systemUTC();

    private ScriptedPsp(HttpServer server) { this.server = server; }

    public static ScriptedPsp start() {
        try {
            HttpServer httpServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            httpServer.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
            ScriptedPsp psp = new ScriptedPsp(httpServer);
            httpServer.createContext("/psp/v1/", psp::route);
            httpServer.start();
            return psp;
        } catch (IOException e) { throw new UncheckedIOException(e); }
    }

    public int port() { return server.getAddress().getPort(); }
    public String baseUrl() { return "http://127.0.0.1:" + port(); }
    public void configureWebhook(String url, String secret, Clock clock) { webhookUrl = url; webhookSecret = secret; webhookClock = clock; }

    public void reset() {
        hangLatch.getAndSet(new CountDownLatch(1)).countDown();
        if (inFlight.get() > 0) {
            Awaitility.await()
                    .atMost(Duration.ofSeconds(5))
                    .pollInterval(Duration.ofMillis(1))
                    .until(() -> inFlight.get() == 0);
        }
        payments.clear(); refunds.clear(); paymentQueue.clear(); refundScript.clear(); endpointCalls.clear(); refCalls.clear();
        defaultPayment.set(PspBehavior.capture()); defaultRefund.set("OK");
        cancelMode.set("NORMAL"); cancelDelay.set(Duration.ZERO); maxConcurrentCancels.set(0);
        capturedTotal.set(0); refundedTotal.set(0); onPaymentRequest = null;
    }

    public ScriptedPsp capture() { return setDefault(PspBehavior.capture()); }
    public ScriptedPsp captureWithoutReply() { return setDefault(PspBehavior.captureWithoutReply()); }
    public ScriptedPsp pending() { return setDefault(PspBehavior.pending()); }
    public ScriptedPsp decline() { return decline("insufficient_funds"); }
    public ScriptedPsp decline(String code) { return setDefault(PspBehavior.decline(code)); }
    public ScriptedPsp captureAmount(long amountMinor) { return setDefault(PspBehavior.captureAmount(amountMinor)); }
    public ScriptedPsp hang() { return setDefault(PspBehavior.hang()); }
    public ScriptedPsp fail500() { return setDefault(PspBehavior.fail500()); }
    public ScriptedPsp enqueue(PspBehavior b) { paymentQueue.add(b); return this; }
    public ScriptedPsp refundSucceed() { defaultRefund.set("OK"); return this; }
    public ScriptedPsp refundFail500() { defaultRefund.set("FAIL_500"); return this; }
    public ScriptedPsp refundSaveThenFail500Once() { refundScript.add("SAVE_THEN_500"); return this; }
    public ScriptedPsp cancelFail500() { cancelMode.set("FAIL_500"); return this; }
    public ScriptedPsp cancelHang() { cancelMode.set("HANG"); return this; }
    public ScriptedPsp cancelDelay(Duration delay) { cancelDelay.set(delay); return this; }
    public ScriptedPsp onPaymentRequest(Consumer<String> hook) { onPaymentRequest = hook; return this; }
    public void releaseHang() { hangLatch.getAndSet(new CountDownLatch(1)).countDown(); }
    public void seedCaptured(String ref, String paymentId, long amountMinor) {
        payments.put(ref, new PspBehavior.PaymentRecord(paymentId, ref, "CAPTURED", amountMinor, null));
        capturedTotal.addAndGet(amountMinor);
    }
    public void seedPending(String ref, String paymentId, long amountMinor) {
        payments.put(ref, new PspBehavior.PaymentRecord(paymentId, ref, "PENDING", amountMinor, null));
    }
    public void settle(String ref, String status) {
        PspBehavior.PaymentRecord before = payments.get(ref);
        if (before == null || !"PENDING".equals(before.status())) throw new IllegalStateException("No pending payment: " + ref);
        payments.put(ref, new PspBehavior.PaymentRecord(before.paymentId(), ref, status, before.amountMinor(), null));
        if ("CAPTURED".equals(status)) capturedTotal.addAndGet(before.amountMinor());
    }
    public int calls(String endpoint) { return counter(endpointCalls, endpoint); }
    public int calls(String endpoint, String ref) { return counter(refCalls, endpoint + ":" + ref); }
    public int inFlight() { return inFlight.get(); }
    public int maxConcurrentCancels() { return maxConcurrentCancels.get(); }
    public long capturedMinor() { return capturedTotal.get(); }
    public long refundedMinor() { return refundedTotal.get(); }
    public ApiClient.ApiResponse webhook(String type, String ref, String paymentId, long amountMinor) {
        return webhook(UUID.randomUUID().toString(), type, ref, paymentId, amountMinor, Map.of(), webhookClock.instant());
    }
    public ApiClient.ApiResponse webhook(String eventId, String type, String ref,
            String paymentId, long amountMinor, Map<String, Object> extraFields, Instant ts) {
        return webhookSender.send(webhookUrl, webhookSecret, eventId, type, ref, paymentId, amountMinor, extraFields, ts);
    }
    public ApiClient.ApiResponse sendRawWebhook(String rawBody, Instant ts) {
        return webhookSender.sendRaw(webhookUrl, webhookSecret, rawBody, ts);
    }
    public static String signWebhook(String rawBody, long epochSeconds, String secret) {
        return PspWebhookSender.sign(rawBody, epochSeconds, secret);
    }
    @Override
    public void close() { reset(); server.stop(0); }
    private ScriptedPsp setDefault(PspBehavior b) { defaultPayment.set(b); return this; }

    private void route(HttpExchange ex) throws IOException {
        CountDownLatch hang = hangLatch.get();
        inFlight.incrementAndGet();
        try {
            String path = ex.getRequestURI().getPath();
            String method = ex.getRequestMethod();
            if ("POST".equals(method) && "/psp/v1/payments".equals(path)) handlePayment(ex, hang);
            else if ("GET".equals(method) && path.startsWith("/psp/v1/payments/by-reference/"))
                handleGetByRef(ex, hang, path.substring("/psp/v1/payments/by-reference/".length()));
            else if ("POST".equals(method) && path.startsWith("/psp/v1/payments/by-reference/") && path.endsWith("/cancel"))
                handleCancel(ex, hang, path.substring("/psp/v1/payments/by-reference/".length(), path.length() - "/cancel".length()));
            else if ("POST".equals(method) && "/psp/v1/refunds".equals(path)) handleRefund(ex);
            else if ("GET".equals(method) && "/psp/v1/test/balance".equals(path))
                writeJson(ex, 200, Map.of("capturedMinor", capturedTotal.get(), "refundedMinor", refundedTotal.get()));
            else writeJson(ex, 404, Map.of("error", "not_found"));
        } finally { inFlight.decrementAndGet(); }
    }

    private void handlePayment(HttpExchange ex, CountDownLatch hang) throws IOException {
        JsonNode body = mapper.readTree(ex.getRequestBody().readAllBytes());
        String ref = body.get("merchantReference").asString();
        long amount = body.get("amountMinor").asLong();
        bump("payments", ref);
        if (onPaymentRequest != null) onPaymentRequest.accept(ref);
        PspBehavior.PaymentRecord existing = payments.get(ref);
        if (existing != null) { writeJson(ex, 200, existing); return; }
        PspBehavior b = paymentQueue.poll();
        if (b == null) b = defaultPayment.get();
        sleep(b.delay());
        switch (b.kind()) {
            case FAIL_500 -> writeJson(ex, 500, Map.of("error", "psp_error"));
            case HANG -> awaitHang(hang);
            case CAPTURE -> writeJson(ex, 200, savePayment(ref, "CAPTURED", amount, null));
            case CAPTURE_AMOUNT -> writeJson(ex, 200, savePayment(ref, "CAPTURED", b.amountMinor(), null));
            case CAPTURE_WITHOUT_REPLY -> { savePayment(ref, "CAPTURED", amount, null); awaitHang(hang); }
            case PENDING -> writeJson(ex, 200, savePayment(ref, "PENDING", amount, null));
            case DECLINE -> writeJson(ex, 200, savePayment(ref, "DECLINED", amount, b.declineCode()));
        }
    }

    private void handleGetByRef(HttpExchange ex, CountDownLatch hang, String ref) throws IOException {
        bump("status", ref);
        PspBehavior b = defaultPayment.get();
        if (b.kind() == PspBehavior.Kind.FAIL_500) { writeJson(ex, 500, Map.of("error", "psp_error")); return; }
        if (b.kind() == PspBehavior.Kind.HANG) { awaitHang(hang); return; }
        PspBehavior.PaymentRecord rec = payments.get(ref);
        if (rec == null) writeJson(ex, 404, Map.of("error", "not_found"));
        else writeJson(ex, 200, rec);
    }

    private void handleCancel(HttpExchange ex, CountDownLatch hang, String ref) throws IOException {
        bump("cancel", ref);
        maxConcurrentCancels.accumulateAndGet(inFlightCancels.incrementAndGet(), Math::max);
        try {
            String mode = cancelMode.get();
            if ("FAIL_500".equals(mode) || defaultPayment.get().kind() == PspBehavior.Kind.FAIL_500) { writeJson(ex, 500, Map.of("error", "psp_error")); return; }
            if ("HANG".equals(mode) || defaultPayment.get().kind() == PspBehavior.Kind.HANG) { awaitHang(hang); return; }
            sleep(cancelDelay.get());
            PspBehavior.PaymentRecord updated = payments.compute(ref, (k, e) -> {
                if (e == null) return new PspBehavior.PaymentRecord("psp_" + UUID.randomUUID(), ref, "CANCELLED", 0, null);
                return "PENDING".equals(e.status()) ? new PspBehavior.PaymentRecord(e.paymentId(), ref, "CANCELLED", e.amountMinor(), null) : e;
            });
            writeJson(ex, 200, updated);
        } finally { inFlightCancels.decrementAndGet(); }
    }

    private void handleRefund(HttpExchange ex) throws IOException {
        JsonNode body = mapper.readTree(ex.getRequestBody().readAllBytes());
        String ref = body.get("merchantReference").asString();
        long amount = body.get("amountMinor").asLong();
        String key = ex.getRequestHeaders().getFirst("Idempotency-Key");
        if (key == null || key.isBlank()) key = UUID.randomUUID().toString();
        bump("refunds", ref);
        String mode = refundScript.poll();
        if (mode == null) mode = defaultRefund.get();
        if ("FAIL_500".equals(mode)) { writeJson(ex, 500, Map.of("error", "refund_failed")); return; }
        boolean[] created = {false};
        PspBehavior.RefundRecord rec = refunds.computeIfAbsent(key, k -> {
            created[0] = true;
            return new PspBehavior.RefundRecord("ref_" + UUID.randomUUID(), ref, amount, "SUCCEEDED");
        });
        if (created[0]) refundedTotal.addAndGet(amount);
        if ("SAVE_THEN_500".equals(mode)) { writeJson(ex, 500, Map.of("error", "reply_lost")); return; }
        writeJson(ex, 200, Map.of("refundId", rec.refundId(), "status", rec.status()));
    }

    private PspBehavior.PaymentRecord savePayment(String ref, String status, long amount, String declineCode) {
        boolean[] created = {false};
        PspBehavior.PaymentRecord rec = payments.computeIfAbsent(ref, k -> {
            created[0] = true;
            return new PspBehavior.PaymentRecord("psp_" + UUID.randomUUID(), ref, status, amount, declineCode);
        });
        if (created[0] && "CAPTURED".equals(status)) capturedTotal.addAndGet(amount);
        return rec;
    }

    private void awaitHang(CountDownLatch hang) {
        try { hang.await(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }

    private void bump(String endpoint, String ref) {
        endpointCalls.computeIfAbsent(endpoint, k -> new AtomicInteger()).incrementAndGet();
        refCalls.computeIfAbsent(endpoint + ":" + ref, k -> new AtomicInteger()).incrementAndGet();
    }

    private static int counter(Map<String, AtomicInteger> map, String key) {
        AtomicInteger value = map.get(key);
        return value != null ? value.get() : 0;
    }

    private static void sleep(Duration d) {
        if (d != null && !d.isZero() && !d.isNegative()) {
            try { Thread.sleep(d.toMillis()); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        }
    }

    private void writeJson(HttpExchange ex, int status, Object payload) throws IOException {
        byte[] bytes = mapper.writeValueAsString(payload).getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json");
        ex.sendResponseHeaders(status, bytes.length);
        try (var out = ex.getResponseBody()) { out.write(bytes); }
    }
}
