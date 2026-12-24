package com.bilet.support;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.CallableStatement;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;

public final class SqlCounter {

    private final Queue<String> executed = new ConcurrentLinkedQueue<>();
    private final AtomicInteger txCount = new AtomicInteger();
    private final Map<String, AtomicInteger> sqlStates = new ConcurrentHashMap<>();
    private final Map<String, List<Runnable>> listeners = new ConcurrentHashMap<>();

    public DataSource wrap(DataSource delegate) {
        return (DataSource) Proxy.newProxyInstance(
                SqlCounter.class.getClassLoader(),
                new Class<?>[]{DataSource.class},
                (proxy, method, args) -> invokeDataSource(delegate, method, args));
    }

    public void reset() {
        executed.clear();
        txCount.set(0);
        sqlStates.clear();
        listeners.clear();
    }

    public List<String> queries() {
        return List.copyOf(executed);
    }

    public int countContaining(String fragment) {
        String needle = fragment.toLowerCase(Locale.ROOT);
        int count = 0;
        for (String sql : executed) {
            if (sql.toLowerCase(Locale.ROOT).contains(needle)) {
                count++;
            }
        }
        return count;
    }

    public int transactions() {
        return txCount.get();
    }

    public int sqlStateCount(String sqlState) {
        AtomicInteger counter = sqlStates.get(sqlState);
        return counter != null ? counter.get() : 0;
    }

    public void onSqlState(String sqlState, Runnable callback) {
        listeners.computeIfAbsent(sqlState, k -> new ArrayList<>()).add(callback);
    }

    private Object invokeDataSource(DataSource delegate, Method method, Object[] args) throws Throwable {
        try {
            Object result = method.invoke(delegate, args);
            if ("getConnection".equals(method.getName()) && result instanceof Connection conn) {
                return wrapConnection(conn);
            }
            return result;
        } catch (InvocationTargetException e) {
            recordSqlException(e.getTargetException());
            throw e.getTargetException();
        }
    }

    private Connection wrapConnection(Connection delegate) {
        boolean[] autoCommit = {true};
        try {
            autoCommit[0] = delegate.getAutoCommit();
        } catch (SQLException ignored) {
        }
        return (Connection) Proxy.newProxyInstance(
                SqlCounter.class.getClassLoader(),
                new Class<?>[]{Connection.class},
                (proxy, method, args) -> {
                    String name = method.getName();
                    if ("setAutoCommit".equals(name) && args != null && args.length == 1 && args[0] instanceof Boolean b) {
                        if (autoCommit[0] && !b) {
                            txCount.incrementAndGet();
                        }
                        autoCommit[0] = b;
                    }
                    try {
                        Object result = method.invoke(delegate, args);
                        if ("prepareStatement".equals(name) && result instanceof PreparedStatement ps && args != null && args.length > 0 && args[0] instanceof String sql) {
                            return wrapStatement(ps, PreparedStatement.class, sql);
                        }
                        if ("prepareCall".equals(name) && result instanceof CallableStatement cs && args != null && args.length > 0 && args[0] instanceof String sql) {
                            return wrapStatement(cs, CallableStatement.class, sql);
                        }
                        if ("createStatement".equals(name) && result instanceof Statement st) {
                            return wrapStatement(st, Statement.class, null);
                        }
                        return result;
                    } catch (InvocationTargetException e) {
                        recordSqlException(e.getTargetException());
                        throw e.getTargetException();
                    }
                });
    }

    private Object wrapStatement(Statement delegate, Class<?> iface, String preparedSql) {
        return Proxy.newProxyInstance(
                SqlCounter.class.getClassLoader(),
                new Class<?>[]{iface},
                (proxy, method, args) -> {
                    String name = method.getName();
                    if (name.startsWith("execute")) {
                        String sql = (args != null && args.length > 0 && args[0] instanceof String s) ? s : preparedSql;
                        if (sql != null) {
                            executed.add(sql);
                        }
                    }
                    try {
                        return method.invoke(delegate, args);
                    } catch (InvocationTargetException e) {
                        recordSqlException(e.getTargetException());
                        throw e.getTargetException();
                    }
                });
    }

    private void recordSqlException(Throwable error) {
        Throwable cursor = error;
        while (cursor != null) {
            if (cursor instanceof SQLException sqlEx) {
                SQLException current = sqlEx;
                while (current != null) {
                    String state = current.getSQLState();
                    if (state != null && !state.isBlank()) {
                        sqlStates.computeIfAbsent(state, k -> new AtomicInteger()).incrementAndGet();
                        List<Runnable> callbacks = listeners.get(state);
                        if (callbacks != null) {
                            for (Runnable cb : List.copyOf(callbacks)) {
                                cb.run();
                            }
                        }
                    }
                    current = current.getNextException();
                }
            }
            cursor = cursor.getCause();
        }
    }
}
