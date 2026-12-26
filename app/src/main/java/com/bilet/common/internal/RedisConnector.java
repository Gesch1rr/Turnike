package com.bilet.common.internal;

import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.stereotype.Component;

@Component
class RedisConnector implements DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(RedisConnector.class);

    private final RedisConnectionFactory connectionFactory;
    private final Duration retryInterval;
    private final Thread retryThread;
    private volatile boolean connected;
    private volatile boolean stopped;

    RedisConnector(RedisConnectionFactory connectionFactory, RedisReconnectProperties properties) {
        this.connectionFactory = connectionFactory;
        this.retryInterval = properties.reconnectInterval();
        this.retryThread = Thread.ofVirtual().name("redis-connector").unstarted(this::retryUntilConnected);
        this.connected = connect();
        if (!connected) {
            log.warn("Redis is not reachable, retrying in background");
            retryThread.start();
        }
    }

    boolean isConnected() {
        return connected;
    }

    @Override
    public void destroy() {
        stopped = true;
        retryThread.interrupt();
    }

    private void retryUntilConnected() {
        try {
            while (!connected && !stopped) {
                Thread.sleep(retryInterval);
                connected = !stopped && connect();
            }
            if (connected) {
                log.info("Redis connection established");
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    private boolean connect() {
        try {
            connectionFactory.getConnection().close();
            return true;
        } catch (RuntimeException ex) {
            log.debug("Redis connection failed: {}", ex.getClass().getSimpleName());
            return false;
        }
    }
}
