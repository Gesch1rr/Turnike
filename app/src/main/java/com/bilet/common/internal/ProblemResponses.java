package com.bilet.common.internal;

import com.bilet.common.api.ApiException;
import com.bilet.common.api.ErrorCode;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.URI;
import java.sql.SQLException;
import java.sql.SQLTimeoutException;
import java.sql.SQLTransientConnectionException;
import java.time.Duration;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;
import org.hibernate.TransactionException;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.dao.TransientDataAccessResourceException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.transaction.CannotCreateTransactionException;
import tools.jackson.databind.json.JsonMapper;

final class ProblemResponses {
    private static final Set<ErrorCode> RETRY_AFTER_CODES = EnumSet.of(
            ErrorCode.SEAT_CONTENDED,
            ErrorCode.RATE_LIMITED,
            ErrorCode.BUSY,
            ErrorCode.PAYMENT_UNAVAILABLE
    );

    private static final Set<String> UNSTORABLE_SQL_STATES = Set.of("22008", "22021");
    private static final String CLOSED_CONNECTION_MESSAGE = "Connection is closed";

    private ProblemResponses() {}

    static ResponseEntity<ProblemDetail> fromApiException(ApiException ex, HttpServletRequest request) {
        return build(ex.code(), ex.fields(), ex.retryAfter(), request);
    }

    static ResponseEntity<ProblemDetail> build(
            ErrorCode code,
            Map<String, Object> fields,
            Duration retryAfter,
            HttpServletRequest request
    ) {
        ProblemDetail problem = problemDetail(code, fields, request);
        ResponseEntity.BodyBuilder builder = ResponseEntity.status(code.httpStatus())
                .contentType(MediaType.APPLICATION_PROBLEM_JSON);
        Long seconds = retryAfterSeconds(code, retryAfter);
        if (seconds != null) {
            builder.header(HttpHeaders.RETRY_AFTER, Long.toString(seconds));
        }
        return builder.body(problem);
    }

    static ResponseEntity<ProblemDetail> buildRaw(int status, String code, HttpServletRequest request) {
        ProblemDetail problem = ProblemDetail.forStatus(status);
        problem.setProperty("code", code);
        URI instance = instanceUri(request);
        if (instance != null) {
            problem.setInstance(instance);
        }
        return ResponseEntity.status(status)
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(problem);
    }

    static ProblemDetail problemDetail(ErrorCode code, Map<String, Object> fields, HttpServletRequest request) {
        ProblemDetail problem = ProblemDetail.forStatus(code.httpStatus());
        problem.setProperty("code", code.name());
        URI instance = instanceUri(request);
        if (instance != null) {
            problem.setInstance(instance);
        }
        if (fields != null) {
            fields.forEach(problem::setProperty);
        }
        return problem;
    }

    static void writeError(
            HttpServletRequest request,
            HttpServletResponse response,
            JsonMapper jsonMapper,
            ErrorCode code
    ) throws IOException {
        response.setStatus(code.httpStatus());
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        ProblemDetail problem = problemDetail(code, Map.of(), request);
        jsonMapper.writeValue(response.getOutputStream(), problem);
    }

    static Long retryAfterSeconds(ErrorCode code, Duration retryAfter) {
        if (retryAfter != null) {
            if (retryAfter.isNegative() || retryAfter.isZero()) {
                return 1L;
            }
            long seconds = retryAfter.getSeconds() + (retryAfter.getNano() > 0 ? 1L : 0L);
            return Math.max(1L, seconds);
        }
        return RETRY_AFTER_CODES.contains(code) ? 1L : null;
    }

    static boolean isDatabaseBusy(Throwable ex) {
        Throwable cur = ex;
        int depth = 0;
        while (cur != null && depth++ < 32) {
            if (cur instanceof CannotGetJdbcConnectionException
                    || cur instanceof DataAccessResourceFailureException
                    || cur instanceof CannotCreateTransactionException
                    || cur instanceof QueryTimeoutException
                    || cur instanceof CannotAcquireLockException
                    || cur instanceof PessimisticLockingFailureException
                    || cur instanceof TransientDataAccessResourceException
                    || cur instanceof SQLTransientConnectionException
                    || cur instanceof SQLTimeoutException
                    || isClosedConnection(cur)) {
                return true;
            }
            if (cur instanceof SQLException sqlEx && hasBusySqlState(sqlEx)) {
                return true;
            }
            for (Throwable suppressed : cur.getSuppressed()) {
                if (suppressed != cur && isDatabaseBusy(suppressed)) {
                    return true;
                }
            }
            cur = cur.getCause();
        }
        return false;
    }

    static boolean isUnstorableValue(Throwable ex) {
        for (Throwable cur = ex; cur != null; cur = cur.getCause()) {
            if (cur instanceof SQLException sqlEx
                    && sqlEx.getSQLState() != null
                    && UNSTORABLE_SQL_STATES.contains(sqlEx.getSQLState())) {
                return true;
            }
        }
        return false;
    }

    // Kopan bağlantıyı havuz kapatır, ardından gelen rollback hatası SQLSTATE taşımaz ve asıl hatayı örter.
    private static boolean isClosedConnection(Throwable ex) {
        return ex instanceof TransactionException
                && ex.getCause() instanceof SQLException sqlEx
                && sqlEx.getSQLState() == null
                && CLOSED_CONNECTION_MESSAGE.equals(sqlEx.getMessage());
    }

    private static boolean hasBusySqlState(SQLException sqlEx) {
        SQLException cur = sqlEx;
        int depth = 0;
        while (cur != null && depth++ < 16) {
            String state = cur.getSQLState();
            if ("40P01".equals(state)
                    || "55P03".equals(state)
                    || "57014".equals(state)
                    || "57P01".equals(state)
                    || "57P02".equals(state)
                    || "57P03".equals(state)
                    || "53300".equals(state)
                    || (state != null && state.startsWith("08"))) {
                return true;
            }
            cur = cur.getNextException();
        }
        return false;
    }

    private static URI instanceUri(HttpServletRequest request) {
        if (request == null || request.getRequestURI() == null || request.getRequestURI().isBlank()) {
            return null;
        }
        try {
            return URI.create(request.getRequestURI());
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }
}
