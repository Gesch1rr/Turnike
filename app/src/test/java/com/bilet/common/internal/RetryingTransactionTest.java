package com.bilet.common.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bilet.common.api.ApiException;
import com.bilet.common.api.ErrorCode;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.UncategorizedSQLException;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

class RetryingTransactionTest {

    @Test
    void GEN_06_55P03_tekrar_sayisi_ve_tukenince_verilen_kod() {
        FakeTransactionManager txManager = new FakeTransactionManager();
        List<Long> sleeps = new ArrayList<>();
        SqlStateRetryingTransaction retrying = new SqlStateRetryingTransaction(txManager, sleeps::add);
        AtomicInteger calls = new AtomicInteger();

        assertThatThrownBy(() -> retrying.run(ErrorCode.SEAT_CONTENDED, () -> {
            calls.incrementAndGet();
            throw new UncategorizedSQLException("lock", "SELECT 1", new SQLException("locked", "55P03"));
        }))
                .isInstanceOf(ApiException.class)
                .extracting(ex -> ((ApiException) ex).code())
                .isEqualTo(ErrorCode.SEAT_CONTENDED);

        assertThat(calls.get()).isEqualTo(4);
        assertThat(txManager.begins).isEqualTo(4);
        assertThat(txManager.rollbacks).isEqualTo(4);
        assertThat(txManager.commits).isZero();
        assertThat(sleeps).hasSize(3).allSatisfy(ms -> assertThat(ms).isBetween(20L, 100L));
    }

    @Test
    void GEN_06_40P01_ucuncu_tekrarda_basarili_olur() {
        FakeTransactionManager txManager = new FakeTransactionManager();
        List<Long> sleeps = new ArrayList<>();
        SqlStateRetryingTransaction retrying = new SqlStateRetryingTransaction(txManager, sleeps::add);
        AtomicInteger calls = new AtomicInteger();

        String result = retrying.run(ErrorCode.BUSY, () -> {
            if (calls.incrementAndGet() < 4) {
                throw new RuntimeException("deadlock", new SQLException("deadlock", "40P01"));
            }
            return "ok";
        });

        assertThat(result).isEqualTo("ok");
        assertThat(calls.get()).isEqualTo(4);
        assertThat(txManager.begins).isEqualTo(4);
        assertThat(txManager.rollbacks).isEqualTo(3);
        assertThat(txManager.commits).isEqualTo(1);
        assertThat(sleeps).hasSize(3).allSatisfy(ms -> assertThat(ms).isBetween(20L, 100L));
    }

    @Test
    void GEN_06_commit_sirasinda_kilit_hatasi_tekrar_edilir() {
        FakeTransactionManager txManager = new FakeTransactionManager();
        txManager.failCommitCount = 2;
        txManager.commitFailure = () -> new TransactionSystemException(
                "commit failed",
                new SQLException("deadlock at commit", "40P01")
        );
        List<Long> sleeps = new ArrayList<>();
        SqlStateRetryingTransaction retrying = new SqlStateRetryingTransaction(txManager, sleeps::add);
        AtomicInteger calls = new AtomicInteger();

        String result = retrying.run(ErrorCode.BUSY, () -> {
            calls.incrementAndGet();
            return "committed";
        });

        assertThat(result).isEqualTo("committed");
        assertThat(calls.get()).isEqualTo(3);
        assertThat(txManager.begins).isEqualTo(3);
        assertThat(sleeps).hasSize(2).allSatisfy(ms -> assertThat(ms).isBetween(20L, 100L));
    }

    @Test
    void GEN_06_baska_sqlstate_tekrar_edilmez() {
        FakeTransactionManager txManager = new FakeTransactionManager();
        List<Long> sleeps = new ArrayList<>();
        SqlStateRetryingTransaction retrying = new SqlStateRetryingTransaction(txManager, sleeps::add);
        AtomicInteger calls = new AtomicInteger();
        UncategorizedSQLException uniqueViolation = new UncategorizedSQLException(
                "unique",
                "INSERT",
                new SQLException("duplicate key", "23505")
        );

        assertThatThrownBy(() -> retrying.run(ErrorCode.BUSY, () -> {
            calls.incrementAndGet();
            throw uniqueViolation;
        })).isSameAs(uniqueViolation);

        assertThat(calls.get()).isEqualTo(1);
        assertThat(txManager.begins).isEqualTo(1);
        assertThat(txManager.rollbacks).isEqualTo(1);
        assertThat(sleeps).isEmpty();
    }

    @Test
    void GEN_06_acik_transaction_icinden_cagrilinca_illegal_state() {
        FakeTransactionManager txManager = new FakeTransactionManager();
        SqlStateRetryingTransaction retrying = new SqlStateRetryingTransaction(txManager, ms -> {});
        TransactionTemplate outer = new TransactionTemplate(txManager);
        AtomicInteger calls = new AtomicInteger();

        assertThatThrownBy(() -> outer.executeWithoutResult(status ->
                retrying.run(ErrorCode.BUSY, () -> {
                    calls.incrementAndGet();
                    return "never";
                })))
                .isInstanceOf(IllegalStateException.class);

        assertThat(calls.get()).isZero();
        assertThat(txManager.begins).isEqualTo(1);
    }

    private static final class FakeTransactionManager extends AbstractPlatformTransactionManager {
        int begins;
        int commits;
        int rollbacks;
        int failCommitCount;
        java.util.function.Supplier<RuntimeException> commitFailure;

        @Override
        protected Object doGetTransaction() {
            return new Object();
        }

        @Override
        protected void doBegin(Object transaction, TransactionDefinition definition) {
            begins++;
        }

        @Override
        protected void doCommit(DefaultTransactionStatus status) {
            if (failCommitCount > 0) {
                failCommitCount--;
                throw commitFailure.get();
            }
            commits++;
        }

        @Override
        protected void doRollback(DefaultTransactionStatus status) {
            rollbacks++;
        }
    }
}
