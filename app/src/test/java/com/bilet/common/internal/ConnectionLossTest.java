package com.bilet.common.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.SQLException;
import java.util.List;
import org.hibernate.HibernateException;
import org.hibernate.TransactionException;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.UncategorizedSQLException;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.orm.jpa.JpaSystemException;

class ConnectionLossTest {

    private final ApiExceptionHandler handler = new ApiExceptionHandler();
    private final MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/test/db");

    @Test
    void GEN_05_geri_alma_kapanmis_baglantiya_denk_gelirse_503_busy() {
        ResponseEntity<ProblemDetail> response = handler.handleUnhandled(
                new JpaSystemException(new TransactionException(
                        "Unable to rollback against JDBC Connection", new SQLException("Connection is closed"))),
                request);

        assertThat(response.getStatusCode().value()).isEqualTo(503);
        assertThat(codeOf(response)).isEqualTo("BUSY");
        assertThat(response.getHeaders().getFirst(HttpHeaders.RETRY_AFTER)).isEqualTo("1");
    }

    @Test
    void GEN_05_baglanti_kopmasi_olmayan_hatalar_500_kalir() {
        List<Exception> programErrors = List.of(
                new UncategorizedSQLException("q", "SELECT 1", new SQLException("beklenmeyen")),
                new UncategorizedSQLException("q", "SELECT 1", new SQLException("Connection is closed")),
                new JpaSystemException(new HibernateException("beklenmeyen")),
                new JpaSystemException(new TransactionException("commit", new SQLException("beklenmeyen"))),
                new JpaSystemException(new TransactionException("commit", new SQLException("kural", "23514"))));

        for (Exception ex : programErrors) {
            ResponseEntity<ProblemDetail> response = handler.handleUnhandled(ex, request);

            assertThat(response.getStatusCode().value()).isEqualTo(500);
            assertThat(codeOf(response)).isEqualTo("INTERNAL_ERROR");
            assertThat(response.getHeaders().getFirst(HttpHeaders.RETRY_AFTER)).isNull();
        }
    }

    private static Object codeOf(ResponseEntity<ProblemDetail> response) {
        return response.getBody().getProperties().get("code");
    }
}
