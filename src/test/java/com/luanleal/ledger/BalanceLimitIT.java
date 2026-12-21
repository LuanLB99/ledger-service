package com.luanleal.ledger;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * LED-005: credito que levaria o saldo acima de NUMERIC(19,2) e uma violacao
 * de dominio (422), e nao um overflow do PostgreSQL (500).
 */
class BalanceLimitIT extends AbstractApiIT {

    private static final String MAX = "99999999999999999.99";

    @Test
    @DisplayName("credito que leva o saldo exatamente ao maximo e aceito")
    void shouldAcceptCreditUpToMax() {
        String accountId = createAccount("Holder de Teste");

        ResponseEntity<String> response = movement(accountId, "CREDIT", MAX, UUID.randomUUID().toString());

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(json(response).read("$.balanceAfter", BigDecimal.class)).isEqualByComparingTo(MAX);
        assertThat(balanceOf(accountId)).isEqualByComparingTo(MAX);
        assertThat(transactionCount(accountId)).isEqualTo(1);
    }

    @Test
    @DisplayName("credito de 0.01 sobre o saldo maximo responde 422 sem efeito e sem reservar a chave")
    void shouldRejectCreditAboveMax() {
        String accountId = createAccount("Holder de Teste");
        movement(accountId, "CREDIT", MAX, UUID.randomUUID().toString());
        String key = UUID.randomUUID().toString();

        ResponseEntity<String> response = movement(accountId, "CREDIT", "0.01", key);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
        assertThat(response.getHeaders().getContentType())
                .isNotNull()
                .satisfies(type -> assertThat(type.isCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON)).isTrue());
        assertThat(json(response).read("$.title", String.class)).isEqualTo("BalanceLimitExceeded");
        assertThat(balanceOf(accountId)).isEqualByComparingTo(MAX);
        assertThat(transactionCount(accountId)).isEqualTo(1);
        assertThat(idempotencyRecordCount(key)).isZero();
    }

    @Test
    @DisplayName("credito muito acima do limite responde 422 sem efeito")
    void shouldRejectCreditFarAboveMax() {
        String accountId = createAccount("Holder de Teste");
        movement(accountId, "CREDIT", "50000000000000000.00", UUID.randomUUID().toString());

        ResponseEntity<String> response =
                movement(accountId, "CREDIT", "50000000000000000.00", UUID.randomUUID().toString());

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
        assertThat(balanceOf(accountId)).isEqualByComparingTo("50000000000000000.00");
        assertThat(transactionCount(accountId)).isEqualTo(1);
    }

    @Test
    @DisplayName("dois creditos concorrentes que juntos passariam do maximo: so um e aplicado")
    void shouldApplyOnlyOneOfTwoConcurrentCreditsThatWouldExceedMax() throws Exception {
        String accountId = createAccount("Holder de Teste");
        movement(accountId, "CREDIT", "99999999999999899.99", UUID.randomUUID().toString()); // MAX - 100.00
        List<String> keys = List.of(UUID.randomUUID().toString(), UUID.randomUUID().toString());

        ExecutorService executor = Executors.newFixedThreadPool(2);
        CyclicBarrier start = new CyclicBarrier(2);
        try {
            List<Future<ResponseEntity<String>>> futures = keys.stream()
                    .map(key -> executor.submit(() -> {
                        start.await(10, TimeUnit.SECONDS);
                        return movement(accountId, "CREDIT", "60.00", key);
                    }))
                    .toList();

            List<HttpStatusCode> statuses = List.of(
                    futures.get(0).get(30, TimeUnit.SECONDS).getStatusCode(),
                    futures.get(1).get(30, TimeUnit.SECONDS).getStatusCode());

            assertThat(statuses).containsExactlyInAnyOrder(HttpStatus.CREATED, HttpStatus.UNPROCESSABLE_ENTITY);
            assertThat(balanceOf(accountId)).isEqualByComparingTo("99999999999999959.99"); // MAX - 40.00
            assertThat(transactionCount(accountId)).isEqualTo(2);

            String rejectedKey = statuses.get(0).equals(HttpStatus.UNPROCESSABLE_ENTITY) ? keys.get(0) : keys.get(1);
            assertThat(idempotencyRecordCount(rejectedKey)).isZero();
        } finally {
            executor.shutdownNow();
        }
    }
}
