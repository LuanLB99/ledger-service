package com.luanleal.ledger.idempotency;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("Registro de idempotencia")
class IdempotencyRecordTest {

    @Test
    @DisplayName("Resposta concluida nao pode ser sobrescrita")
    void completedResponseCannotBeOverwritten() {
        IdempotencyRecord record = new IdempotencyRecord();
        record.complete(201, "{\"id\":\"original\"}");

        assertThatThrownBy(() -> record.complete(201, "{\"id\":\"outra\"}"))
                .isInstanceOf(IllegalStateException.class);

        assertThat(record.getResponseBody()).isEqualTo("{\"id\":\"original\"}");
        assertThat(record.getResponseStatus()).isEqualTo(201);
    }
}
