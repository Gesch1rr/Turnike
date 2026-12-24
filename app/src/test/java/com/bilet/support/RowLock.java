package com.bilet.support;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Duration;
import java.util.regex.Pattern;
import org.awaitility.Awaitility;
import org.springframework.jdbc.core.simple.JdbcClient;

public final class RowLock implements AutoCloseable {

    private static final Pattern IDENTIFIER = Pattern.compile("^[a-z_][a-z0-9_]*$");

    private final Connection connection;
    private final JdbcClient observer;
    private boolean finished;

    public RowLock(String jdbcUrl, String username, String password, JdbcClient observer) {
        this.observer = observer;
        try {
            this.connection = DriverManager.getConnection(jdbcUrl, username, password);
            this.connection.setAutoCommit(false);
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to open RowLock connection", e);
        }
    }

    public RowLock lock(String table, String idColumn, Object id) {
        return lockWithClause(table, idColumn, id, "FOR NO KEY UPDATE");
    }

    public RowLock lock(String table, Object id) {
        return lock(table, "id", id);
    }

    public RowLock lockForUpdate(String table, String idColumn, Object id) {
        return lockWithClause(table, idColumn, id, "FOR UPDATE");
    }

    public RowLock lockForUpdate(String table, Object id) {
        return lockForUpdate(table, "id", id);
    }

    public int execute(String sql, Object... params) {
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) {
                ps.setObject(i + 1, params[i]);
            }
            return ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("RowLock execute failed", e);
        }
    }

    public void awaitBlocked(int expectedCount) {
        awaitBlocked(expectedCount, Duration.ofSeconds(5));
    }

    public void awaitBlocked(int expectedCount, Duration timeout) {
        Awaitility.await()
                .atMost(timeout)
                .pollInterval(Duration.ofMillis(20))
                .until(() -> blockedSessions() >= expectedCount);
    }

    public int blockedSessions() {
        Integer count = observer.sql(
                        "SELECT count(*) FROM pg_stat_activity "
                                + "WHERE datname = current_database() "
                                + "AND pid <> pg_backend_pid() "
                                + "AND wait_event_type = 'Lock'")
                .query(Integer.class)
                .single();
        return count != null ? count : 0;
    }

    public void commit() {
        if (finished) {
            return;
        }
        finished = true;
        try {
            connection.commit();
        } catch (SQLException e) {
            throw new IllegalStateException("RowLock commit failed", e);
        } finally {
            closeQuietly();
        }
    }

    public void rollback() {
        if (finished) {
            return;
        }
        finished = true;
        try {
            connection.rollback();
        } catch (SQLException e) {
            throw new IllegalStateException("RowLock rollback failed", e);
        } finally {
            closeQuietly();
        }
    }

    @Override
    public void close() {
        rollback();
    }

    private RowLock lockWithClause(String table, String idColumn, Object id, String clause) {
        validateIdentifier(table);
        validateIdentifier(idColumn);
        String sql = "SELECT 1 FROM " + table + " WHERE " + idColumn + " = ? " + clause;
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setObject(1, id);
            try (var rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new IllegalStateException("Row not found: " + table + "." + idColumn + "=" + id);
                }
            }
            return this;
        } catch (SQLException e) {
            throw new IllegalStateException("RowLock failed on " + table, e);
        }
    }

    private static void validateIdentifier(String name) {
        if (name == null || !IDENTIFIER.matcher(name).matches()) {
            throw new IllegalArgumentException("Invalid SQL identifier: " + name);
        }
    }

    private void closeQuietly() {
        try {
            connection.close();
        } catch (SQLException ignored) {
        }
    }
}
