package com.bilet.support;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

public final class MailStub implements AutoCloseable {

    public record ReceivedMail(String from, List<String> recipients, String rawMessage, String subject, String body) {}

    private final ServerSocket serverSocket;
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
    private final List<ReceivedMail> mails = new CopyOnWriteArrayList<>();
    private final Set<Socket> activeSockets = ConcurrentHashMap.newKeySet();
    private final AtomicReference<Duration> delay = new AtomicReference<>(Duration.ZERO);
    private final AtomicInteger rejectRemaining = new AtomicInteger();
    private final AtomicInteger rejectCode = new AtomicInteger();
    private volatile boolean rejectAll;
    private volatile boolean hang;
    private volatile Consumer<ReceivedMail> onMessage;
    private volatile boolean running = true;

    private MailStub(ServerSocket serverSocket) {
        this.serverSocket = serverSocket;
    }

    public static MailStub start() {
        try {
            ServerSocket ss = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
            MailStub stub = new MailStub(ss);
            stub.executor.submit(stub::acceptLoop);
            return stub;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public int port() { return serverSocket.getLocalPort(); }
    public void delay(Duration d) { delay.set(d != null ? d : Duration.ZERO); }
    public void rejectNext(int count, int smtpCode) { rejectCode.set(smtpCode); rejectRemaining.set(count); rejectAll = false; }
    public void rejectAll(int smtpCode) { rejectCode.set(smtpCode); rejectAll = true; }
    public void hang() { hang = true; }
    public void onMessage(Consumer<ReceivedMail> hook) { onMessage = hook; }
    public List<ReceivedMail> received() { return List.copyOf(mails); }
    public int count() { return mails.size(); }

    public void reset() {
        mails.clear();
        delay.set(Duration.ZERO);
        rejectRemaining.set(0);
        rejectCode.set(0);
        rejectAll = false;
        hang = false;
        onMessage = null;
        for (Socket s : activeSockets) { closeQuietly(s); }
        activeSockets.clear();
    }

    @Override
    public void close() {
        running = false;
        reset();
        try { serverSocket.close(); } catch (IOException ignored) {}
        executor.shutdownNow();
    }

    private void acceptLoop() {
        while (running) {
            try {
                Socket socket = serverSocket.accept();
                activeSockets.add(socket);
                executor.submit(() -> handleConnection(socket));
            } catch (IOException e) {
                if (!running) return;
            }
        }
    }

    private void handleConnection(Socket socket) {
        try (socket) {
            if (hang) { socket.getInputStream().read(); return; }
            var in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
            var out = new BufferedWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8));
            if (shouldReject()) { writeLine(out, rejectCode.get() + " Temporary failure"); return; }
            writeLine(out, "220 localhost SMTP MailStub");
            String from = null;
            List<String> recipients = new ArrayList<>();
            String line;
            while ((line = in.readLine()) != null) {
                String upper = line.toUpperCase(Locale.ROOT);
                if (upper.startsWith("EHLO")) {
                    writeLine(out, "250-localhost");
                    writeLine(out, "250 SIZE 10485760");
                } else if (upper.startsWith("HELO")) {
                    writeLine(out, "250 localhost");
                } else if (upper.startsWith("MAIL FROM:")) {
                    from = extractAddress(line.substring(10));
                    writeLine(out, "250 OK");
                } else if (upper.startsWith("RCPT TO:")) {
                    recipients.add(extractAddress(line.substring(8)));
                    writeLine(out, "250 OK");
                } else if ("DATA".equals(upper)) {
                    writeLine(out, "354 End data with <CR><LF>.<CR><LF>");
                    String raw = readData(in);
                    sleepDelay();
                    ReceivedMail mail = parseMail(from, recipients, raw);
                    mails.add(mail);
                    Consumer<ReceivedMail> hook = onMessage;
                    if (hook != null) hook.accept(mail);
                    writeLine(out, "250 OK");
                    from = null;
                    recipients = new ArrayList<>();
                } else if ("RSET".equals(upper)) {
                    from = null;
                    recipients = new ArrayList<>();
                    writeLine(out, "250 OK");
                } else if ("QUIT".equals(upper)) {
                    writeLine(out, "221 Bye");
                    return;
                } else {
                    writeLine(out, "250 OK");
                }
            }
        } catch (IOException ignored) {
        } finally {
            activeSockets.remove(socket);
        }
    }

    private boolean shouldReject() {
        return rejectAll || rejectRemaining.getAndUpdate(v -> v > 0 ? v - 1 : 0) > 0;
    }

    private void sleepDelay() {
        Duration d = delay.get();
        if (!d.isZero() && !d.isNegative()) {
            try { Thread.sleep(d.toMillis()); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        }
    }

    private static String readData(BufferedReader in) throws IOException {
        StringBuilder sb = new StringBuilder();
        String line;
        while ((line = in.readLine()) != null) {
            if (".".equals(line)) break;
            if (line.startsWith("..")) line = line.substring(1);
            sb.append(line).append("\r\n");
        }
        return sb.toString();
    }

    private static ReceivedMail parseMail(String from, List<String> recipients, String raw) {
        String subject = "";
        int split = raw.indexOf("\r\n\r\n");
        String headers = split >= 0 ? raw.substring(0, split) : raw;
        String body = split >= 0 ? raw.substring(split + 4) : "";
        for (String h : headers.split("\r\n")) {
            if (h.toLowerCase(Locale.ROOT).startsWith("subject:")) { subject = h.substring(8).trim(); break; }
        }
        return new ReceivedMail(from, List.copyOf(recipients), raw, subject, body);
    }

    private static String extractAddress(String raw) {
        String trimmed = raw.trim();
        int lt = trimmed.indexOf('<');
        int gt = trimmed.indexOf('>');
        return (lt >= 0 && gt > lt) ? trimmed.substring(lt + 1, gt) : trimmed;
    }

    private static void writeLine(BufferedWriter out, String line) throws IOException {
        out.write(line);
        out.write("\r\n");
        out.flush();
    }

    private static void closeQuietly(Socket socket) {
        try { socket.close(); } catch (IOException ignored) {}
    }
}
