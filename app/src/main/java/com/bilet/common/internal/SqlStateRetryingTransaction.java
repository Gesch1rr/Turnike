package com.bilet.common.internal;

import com.bilet.common.api.ApiException;
import com.bilet.common.api.ErrorCode;
import com.bilet.common.api.RetryingTransaction;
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
    private final LongConsumer sleeper;

    @Autowired
    SqlStateRetryingTransaction(PlatformTransactionManager transactionManager) {
        this(transactionManager, SqlStateRetryingTransaction::sleepMillis);
    }

    SqlStateRetryingTransaction(PlatformTransactionManager transactionManager, LongConsumer sleeper) {
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.transactionTemplate.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.sleeper = sleeper;
    }

    @Override
    public <T> T run(ErrorCode exhausted, Supplier<T> work) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("RetryingTransaction cannot be called inside an active transaction");
        }
        for (int attempt = 0; attempt <= MAX_RETRIES; attempt++) {
            try {
                return transactionTemplate.execute(status -> work.get());
            } catch (RuntimeException ex) {
                if (!isRetryableSqlState(ex)) {
                    throw ex;
                }
                if (attempt == MAX_RETRIES) {
                    throw new ApiException(exhausted);
                }
                long delayMs = ThreadLocalRandom.current().nextLong(MIN_BACKOFF_MS, MAX_BACKOFF_MS + 1L);
                sleeper.accept(delayMs);
                if (Thread.currentThread().isInterrupted()) {
                    throw new ApiException(exhausted);
                }
            }
        }
        throw new ApiException(exhausted);
    }

    static boolean isRetryableSqlState(Throwable ex) {
        Throwable cur = ex;
        int depth = 0;
        while (cur != null && depth++ < 32) {
            if (cur instanceof SQLException sqlEx && matchesRetryableState(sqlEx)) {
                return true;
            }
            for (Throwable suppressed : cur.getSuppressed()) {
                if (suppressed != cur && isRetryableSqlState(suppressed)) {
                    return true;
                }
            }
            cur = cur.getCause();
        }
        return false;
    }

    private static boolean matchesRetryableState(SQLException sqlEx) {
        SQLException cur = sqlEx;
        int depth = 0;
        while (cur != null && depth++ < 16) {
            String state = cur.getSQLState();
            if ("40P01".equals(state) || "55P03".equals(state)) {
                return true;
            }
            cur = cur.getNextException();
        }
        return false;
    }

    private static void sleepMillis(long delayMs) {
        try {
            Thread.sleep(delayMs);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }
}
