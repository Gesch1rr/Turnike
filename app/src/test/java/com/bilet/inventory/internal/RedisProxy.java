package com.bilet.inventory.internal;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

final class RedisProxy implements AutoCloseable {

    private final ServerSocket server;
    private final String targetHost;
    private final int targetPort;
    private final Set<Socket> sockets = ConcurrentHashMap.newKeySet();
    private final Object flowLock = new Object();
    private volatile boolean answering;
    private volatile boolean frozen;

    RedisProxy(String targetHost, int targetPort) {
        this.targetHost = targetHost;
        this.targetPort = targetPort;
        try {
            this.server = new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        Thread.ofVirtual().start(this::acceptAll);
    }

    int port() {
        return server.getLocalPort();
    }

    void answer() {
        answering = true;
        unfreeze();
    }

    void freeze() {
        synchronized (flowLock) {
            frozen = true;
        }
    }

    void unfreeze() {
        synchronized (flowLock) {
            frozen = false;
            flowLock.notifyAll();
        }
    }

    int openSockets() {
        return (int) sockets.stream().filter(socket -> !socket.isClosed()).count();
    }

    void fallSilent() {
        answering = false;
        unfreeze();
        sockets.forEach(RedisProxy::closeQuietly);
        sockets.clear();
    }

    @Override
    public void close() throws IOException {
        server.close();
        fallSilent();
    }

    private void acceptAll() {
        while (!server.isClosed()) {
            try {
                Socket client = server.accept();
                sockets.add(client);
                if (answering) {
                    Socket target = new Socket(targetHost, targetPort);
                    sockets.add(target);
                    Thread.ofVirtual().start(() -> copy(client, target));
                    Thread.ofVirtual().start(() -> copy(target, client));
                }
            } catch (IOException ignored) {
            }
        }
    }

    private void copy(Socket from, Socket to) {
        byte[] buffer = new byte[8192];
        try (from; to) {
            InputStream in = from.getInputStream();
            OutputStream out = to.getOutputStream();
            while (true) {
                waitWhileFrozen();
                int read = in.read(buffer);
                if (read == -1) {
                    break;
                }
                waitWhileFrozen();
                out.write(buffer, 0, read);
                out.flush();
            }
        } catch (IOException ignored) {
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        } finally {
            sockets.remove(from);
            sockets.remove(to);
        }
    }

    private void waitWhileFrozen() throws InterruptedException {
        synchronized (flowLock) {
            while (frozen) {
                flowLock.wait();
            }
        }
    }

    private static void closeQuietly(Socket socket) {
        try {
            socket.close();
        } catch (IOException ignored) {
        }
    }
}
