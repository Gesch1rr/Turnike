package com.bilet.common.internal;

import com.bilet.common.api.ApiException;
import com.bilet.common.api.ErrorCode;
import com.bilet.common.api.RetryingTransaction;
import io.micrometer.core.instrument.MeterRegistry;
import java.sql.SQLException;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.LongConsumer;
import java.util.function.Supplier;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

@Component
class SqlStateRetryingTransaction implements RetryingTransaction {
    private static final int MAX_RETRIES = 3;
    private static final long MIN_BACKOFF_MS = 20L;
    private static final long MAX_BACKOFF_MS = 100L;

    private final TransactionTemplate transactionTemplate;
    private final MeterRegistry meterRegistry;
    private final LongConsumer sleeper;

    @Autowired
    SqlStateRetryingTransaction(PlatformTransactionManager transactionManager, MeterRegistry meterRegistry) {
        this(transactionManager, meterRegistry, SqlStateRetryingTransaction::sleepMillis);
    }

    SqlStateRetryingTransaction(
            PlatformTransactionManager transactionManager,
            MeterRegistry meterRegistry,
            LongConsumer sleeper
    ) {
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.transactionTemplate.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.meterRegistry = meterRegistry;
        this.sleeper = sleeper;
    }

    @Override
    public <T> T run(ErrorCode exhausted, Supplier<T> work) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("RetryingTransaction cannot be called inside an active transaction");
        }
        for (int attempt = 0; attempt <= MAX_RETRIES; attempt++) {
            try {
                T result = transactionTemplate.execute(status -> work.get());
                countOutcome(attempt, "success");
                return result;
            } catch (RuntimeException ex) {
                String sqlState = retryableSqlState(ex);
                if (sqlState == null) {
                    countOutcome(attempt, "rejected");
                    throw ex;
                }
                if (attempt == MAX_RETRIES) {
                    meterRegistry.counter("tx.retry.exhausted").increment();
                    countOutcome(attempt, "exhausted");
                    throw new ApiException(exhausted);
                }
                long delayMs = ThreadLocalRandom.current().nextLong(MIN_BACKOFF_MS, MAX_BACKOFF_MS + 1L);
                sleeper.accept(delayMs);
                if (Thread.currentThread().isInterrupted()) {
                    throw new ApiException(exhausted);
                }
                meterRegistry.counter("tx.retry", "sqlstate", sqlState).increment();
            }
        }
        throw new ApiException(exhausted);
    }

    private void countOutcome(int attempt, String result) {
        if (attempt > 0) {
            meterRegistry.counter("tx.retry.outcome", "result", result).increment();
        }
    }

    static String retryableSqlState(Throwable ex) {
        Throwable cur = ex;
        int depth = 0;
        while (cur != null && depth++ < 32) {
            if (cur instanceof SQLException sqlEx) {
                String state = matchingRetryableState(sqlEx);
                if (state != null) {
                    return state;
                }
            }
            for (Throwable suppressed : cur.getSuppressed()) {
                if (suppressed != cur) {
                    String state = retryableSqlState(suppressed);
                    if (state != null) {
                        return state;
                    }
                }
            }
            cur = cur.getCause();
        }
        return null;
    }

    private static String matchingRetryableState(SQLException sqlEx) {
        SQLException cur = sqlEx;
        int depth = 0;
        while (cur != null && depth++ < 16) {
            String state = cur.getSQLState();
            if ("40P01".equals(state) || "55P03".equals(state)) {
                return state;
            }
            cur = cur.getNextException();
        }
        return null;
    }

    private static void sleepMillis(long delayMs) {
        try {
            Thread.sleep(delayMs);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }
}
