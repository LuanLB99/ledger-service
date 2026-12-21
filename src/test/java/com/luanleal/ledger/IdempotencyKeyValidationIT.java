package com.luanleal.ledger;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

import java.math.BigDecimal;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * LED-002 e LED-003: a Idempotency-Key e validada antes de qualquer efeito,
 * e entrada invalida responde 400, nunca 409.
 */
class IdempotencyKeyValidationIT extends AbstractApiIT {

    private static final String TRANSACTIONS = "/accounts/%s/transactions";

    @Test
    @DisplayName("header ausente responde 400 em RFC 7807 sem efeito")
    void shouldRejectMissingKey() {
        String accountId = createAccount("Holder de Teste");

        ResponseEntity<String> response = post(TRANSACTIONS.formatted(accountId), """
                {"type": "CREDIT", "amount": 10.00}""");

        assertRejectedWithoutEffect(response, accountId);
    }

    // O Tomcat remove espacos nas pontas do valor de um header (OWS, RFC 9110),
    // entao "   " chega ao controller como "". As duas formas sao recusadas.
    @ParameterizedTest(name = "chave [{0}]")
    @ValueSource(strings = {"", "   "})
    @DisplayName("header vazio ou so com espacos responde 400 sem efeito")
    void shouldRejectBlankKey(String key) {
        String accountId = createAccount("Holder de Teste");

        ResponseEntity<String> response = movement(accountId, "CREDIT", "10.00", key);

        assertRejectedWithoutEffect(response, accountId);
        assertThat(idempotencyRecordCount(key)).isZero();
        assertThat(idempotencyRecordCount(key.strip())).isZero();
    }

    @Test
    @DisplayName("chave com 256 caracteres responde 400, e nao 409, sem efeito")
    void shouldRejectKeyAboveMaxLength() {
        String accountId = createAccount("Holder de Teste");
        String key = uniqueKeyOfLength(256);

        ResponseEntity<String> response = movement(accountId, "CREDIT", "10.00", key);

        assertRejectedWithoutEffect(response, accountId);
        assertThat(idempotencyRecordCount(key)).isZero();
        assertThat(json(response).read("$.detail", String.class))
                .contains("Idempotency-Key")
                .doesNotContainIgnoringCase("sql")
                .doesNotContain("ERROR:");
    }

    @Test
    @DisplayName("chave com exatamente 255 caracteres e aceita")
    void shouldAcceptKeyAtMaxLength() {
        assertAccepted(uniqueKeyOfLength(255));
    }

    @Test
    @DisplayName("chave com um unico caractere e aceita")
    void shouldAcceptSingleCharacterKey() {
        assertAccepted("x");
    }

    @Test
    @DisplayName("chave comum (UUID) e aceita")
    void shouldAcceptRegularKey() {
        assertAccepted(UUID.randomUUID().toString());
    }

    private void assertAccepted(String key) {
        String accountId = createAccount("Holder de Teste");

        ResponseEntity<String> response = movement(accountId, "CREDIT", "10.00", key);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(json(response).read("$.balanceAfter", BigDecimal.class)).isEqualByComparingTo("10.00");
        assertThat(balanceOf(accountId)).isEqualByComparingTo("10.00");
        assertThat(transactionCount(accountId)).isEqualTo(1);
        assertThat(idempotencyRecordCount(key)).isEqualTo(1);
    }

    private void assertRejectedWithoutEffect(ResponseEntity<String> response, String accountId) {
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(response.getHeaders().getContentType())
                .isNotNull()
                .satisfies(type -> assertThat(type.isCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON)).isTrue());
        assertThat(json(response).read("$.status", Integer.class)).isEqualTo(400);
        assertThat(balanceOf(accountId)).isEqualByComparingTo("0.00");
        assertThat(transactionCount(accountId)).isZero();
    }

    private static String uniqueKeyOfLength(int length) {
        String prefix = UUID.randomUUID().toString();
        return prefix + "k".repeat(length - prefix.length());
    }
}
