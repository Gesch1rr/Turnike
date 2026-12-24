package com.bilet.support;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.IThrowableProxy;
import ch.qos.logback.core.read.ListAppender;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.LoggerFactory;

public final class Logs {

    private final ListAppender<ILoggingEvent> appender = new ListAppender<>();
    private final Map<String, Level> originalLevels = new LinkedHashMap<>();
    private boolean attached;

    public synchronized void start() {
        appender.list.clear();
        if (!attached) {
            appender.start();
            rootLogger().addAppender(appender);
            attached = true;
        }
    }

    public synchronized void reset() {
        restoreLevels();
        appender.list.clear();
    }

    public synchronized void stop() {
        restoreLevels();
        if (attached) {
            rootLogger().detachAppender(appender);
            appender.stop();
            attached = false;
        }
        appender.list.clear();
    }

    public synchronized void setLevel(String loggerName, Level level) {
        Logger logger = (Logger) LoggerFactory.getLogger(loggerName);
        originalLevels.putIfAbsent(loggerName, logger.getLevel());
        logger.setLevel(level);
    }

    public List<String> messages() {
        return List.copyOf(appender.list).stream()
                .map(Logs::formatEvent)
                .toList();
    }

    public List<String> errors() {
        return List.copyOf(appender.list).stream()
                .filter(e -> e.getLevel().isGreaterOrEqual(Level.ERROR))
                .map(Logs::formatEvent)
                .toList();
    }

    public boolean contains(String fragment) {
        for (ILoggingEvent event : List.copyOf(appender.list)) {
            if (formatEvent(event).contains(fragment)) {
                return true;
            }
        }
        return false;
    }

    public boolean containsError(String fragment) {
        for (ILoggingEvent event : List.copyOf(appender.list)) {
            if (event.getLevel().isGreaterOrEqual(Level.ERROR) && formatEvent(event).contains(fragment)) {
                return true;
            }
        }
        return false;
    }

    private void restoreLevels() {
        for (Map.Entry<String, Level> entry : originalLevels.entrySet()) {
            Logger logger = (Logger) LoggerFactory.getLogger(entry.getKey());
            logger.setLevel(entry.getValue());
        }
        originalLevels.clear();
    }

    private static Logger rootLogger() {
        return (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
    }

    private static String formatEvent(ILoggingEvent event) {
        StringBuilder sb = new StringBuilder();
        if (event.getFormattedMessage() != null) {
            sb.append(event.getFormattedMessage());
        }
        IThrowableProxy proxy = event.getThrowableProxy();
        while (proxy != null) {
            if (proxy.getMessage() != null) {
                sb.append(' ').append(proxy.getMessage());
            }
            proxy = proxy.getCause();
        }
        return sb.toString();
    }
}
