package com.luanleal.ledger.shared.exception;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.ProblemDetail;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("Tratamento de falhas de persistencia")
class GlobalExceptionHandlerTest {

    @Test
    @DisplayName("Falha inesperada de persistencia vira 500 sem expor detalhes do banco")
    void unexpectedPersistenceFailureDoesNotLeakDatabaseDetails() {
        DataIntegrityViolationException ex = new DataIntegrityViolationException(
                "could not execute statement [ERROR: value too long for type character varying(255)] "
                        + "[insert into idempotency_records (idempotency_key) values (?)]; SQL state [22001]");

        ProblemDetail problem = new GlobalExceptionHandler().handleUnexpectedPersistenceFailure(ex);

        assertThat(problem.getStatus()).isEqualTo(500);
        assertThat(problem.getDetail())
                .doesNotContain("ERROR")
                .doesNotContain("22001")
                .doesNotContainIgnoringCase("insert")
                .doesNotContain("varying");
    }
}
