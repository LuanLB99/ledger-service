package com.luanleal.ledger;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.math.BigDecimal;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * LED-004: valores monetariamente equivalentes (10, 10.0, 10.00) formam a
 * mesma identidade de requisicao; valores diferentes continuam rejeitados.
 */
class RequestHashNormalizationIT extends AbstractApiIT {

    @ParameterizedTest(name = "{0} seguido de {1}")
    @CsvSource({"10, 10.00", "10.0, 10", "10.00, 10.0"})
    @DisplayName("valores equivalentes com a mesma chave devolvem a resposta original")
    void shouldReplayEquivalentAmounts(String firstAmount, String secondAmount) {
        String accountId = createAccount("Holder de Teste");
        String key = UUID.randomUUID().toString();

        ResponseEntity<String> first = movement(accountId, "CREDIT", firstAmount, key);
        ResponseEntity<String> second = movement(accountId, "CREDIT", secondAmount, key);

        assertThat(first.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(second.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(json(second).read("$.id", String.class)).isEqualTo(json(first).read("$.id", String.class));
        assertThat(json(second).read("$.amount", BigDecimal.class)).isEqualByComparingTo("10.00");
        assertThat(balanceOf(accountId)).isEqualByComparingTo("10.00");
        assertThat(transactionCount(accountId)).isEqualTo(1);
    }

    @Test
    @DisplayName("10.00 seguido de 10.01 com a mesma chave e rejeitado")
    void shouldRejectDifferentAmount() {
        String accountId = createAccount("Holder de Teste");
        String key = UUID.randomUUID().toString();

        movement(accountId, "CREDIT", "10.00", key);
        ResponseEntity<String> second = movement(accountId, "CREDIT", "10.01", key);

        assertThat(second.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
        assertThat(balanceOf(accountId)).isEqualByComparingTo("10.00");
        assertThat(transactionCount(accountId)).isEqualTo(1);
    }

    @Test
    @DisplayName("CREDIT seguido de DEBIT com a mesma chave e rejeitado")
    void shouldRejectDifferentType() {
        String accountId = createAccount("Holder de Teste");
        String key = UUID.randomUUID().toString();

        movement(accountId, "CREDIT", "10", key);
        ResponseEntity<String> second = movement(accountId, "DEBIT", "10", key);

        assertThat(second.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
        assertThat(balanceOf(accountId)).isEqualByComparingTo("10.00");
        assertThat(transactionCount(accountId)).isEqualTo(1);
    }

    @Test
    @DisplayName("mesmo valor normalizado em outra conta com a mesma chave e rejeitado")
    void shouldRejectSameAmountOnAnotherAccount() {
        String firstAccount = createAccount("Holder A");
        String secondAccount = createAccount("Holder B");
        String key = UUID.randomUUID().toString();

        movement(firstAccount, "CREDIT", "10", key);
        ResponseEntity<String> second = movement(secondAccount, "CREDIT", "10.00", key);

        assertThat(second.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
        assertThat(balanceOf(firstAccount)).isEqualByComparingTo("10.00");
        assertThat(balanceOf(secondAccount)).isEqualByComparingTo("0.00");
        assertThat(transactionCount(secondAccount)).isZero();
    }

    @Test
    @DisplayName("valor com mais casas decimais que o permitido e recusado sem reservar a chave")
    void shouldRejectExcessivePrecision() {
        String accountId = createAccount("Holder de Teste");
        String key = UUID.randomUUID().toString();

        ResponseEntity<String> response = movement(accountId, "CREDIT", "10.001", key);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(json(response).read("$.detail", String.class)).startsWith("amount: ");
        assertThat(balanceOf(accountId)).isEqualByComparingTo("0.00");
        assertThat(transactionCount(accountId)).isZero();
        assertThat(idempotencyRecordCount(key)).isZero();
    }
}
