package com.luanleal.ledger;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;

class IdempotencyIT extends AbstractApiIT {

    @Test
    @DisplayName("requisicao repetida com a mesma chave nao gera efeito duplicado")
    void shouldNotApplyTheSameTransactionTwice() {
        String accountId = createAccount("Holder de Teste");
        String key = UUID.randomUUID().toString();

        ResponseEntity<String> first = movement(accountId, "CREDIT", "150.00", key);
        ResponseEntity<String> second = movement(accountId, "CREDIT", "150.00", key);

        assertThat(first.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(second.getStatusCode()).isEqualTo(HttpStatus.CREATED);

        assertThat(json(second).read("$.id", String.class))
                .isEqualTo(json(first).read("$.id", String.class));

        assertThat(balanceOf(accountId)).isEqualByComparingTo("150.00");
    }

    @Test
    @DisplayName("mesma chave com payload diferente e rejeitada")
    void shouldRejectKeyReuseWithDifferentPayload() {
        String accountId = createAccount("Holder de Teste");
        String key = UUID.randomUUID().toString();

        movement(accountId, "CREDIT", "150.00", key);
        ResponseEntity<String> conflicting = movement(accountId, "CREDIT", "999.00", key);

        assertThat(conflicting.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
        assertThat(balanceOf(accountId)).isEqualByComparingTo("150.00");
    }

    @Test
    @DisplayName("debito acima do saldo e rejeitado e nao altera a conta")
    void shouldRejectDebitAboveBalance() {
        String accountId = createAccount("Holder de Teste");
        movement(accountId, "CREDIT", "100.00", UUID.randomUUID().toString());

        ResponseEntity<String> response =
                movement(accountId, "DEBIT", "100.01", UUID.randomUUID().toString());

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
        assertThat(balanceOf(accountId)).isEqualByComparingTo("100.00");
    }

    @Test
    @DisplayName("duas requisicoes simultaneas com a mesma chave creditam uma vez so")
    void shouldApplyOnlyOnceUnderConcurrentSameKey() throws Exception {
        String accountId = createAccount("Holder de Teste");
        String key = UUID.randomUUID().toString();

        ExecutorService executor = Executors.newFixedThreadPool(2);
        List<Callable<ResponseEntity<String>>> calls = List.of(
                () -> movement(accountId, "CREDIT", "150.00", key),
                () -> movement(accountId, "CREDIT", "150.00", key));

        List<Future<ResponseEntity<String>>> futures = executor.invokeAll(calls);
        executor.shutdown();

        List<HttpStatusCode> statuses = List.of(
                futures.get(0).get().getStatusCode(),
                futures.get(1).get().getStatusCode());

        // A perdedora da corrida pode sair por dois caminhos legitimos: 409 se
        // colidiu na reserva da chave, ou 201 devolvendo a resposta original se a
        // vencedora ja havia concluido. O que nao pode acontecer, em nenhum dos
        // dois, e o saldo somar duas vezes.
        assertThat(statuses)
                .allMatch(status -> status.equals(HttpStatus.CREATED) || status.equals(HttpStatus.CONFLICT));
        assertThat(statuses).contains(HttpStatus.CREATED);

        assertThat(balanceOf(accountId)).isEqualByComparingTo("150.00");
    }

    // ---------- LED-001: reserva atomica ----------

    @Test
    @DisplayName("replay sequencial devolve a resposta original e nao reescreve o registro")
    void shouldReplayOriginalResponseWithoutRewritingRecord() {
        String accountId = createAccount("Holder de Teste");
        String key = UUID.randomUUID().toString();

        ResponseEntity<String> first = movement(accountId, "CREDIT", "150.00", key);
        Map<String, Object> storedAfterFirst = idempotencyRecord(key);
        ResponseEntity<String> replay = movement(accountId, "CREDIT", "150.00", key);

        assertThat(replay.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(json(replay).read("$.id", String.class)).isEqualTo(json(first).read("$.id", String.class));
        assertThat(json(replay).read("$.balanceAfter", BigDecimal.class)).isEqualByComparingTo("150.00");
        assertThat(json(replay).read("$.createdAt", String.class))
                .isEqualTo(json(first).read("$.createdAt", String.class));
        assertThat(idempotencyRecord(key)).isEqualTo(storedAfterFirst);
        assertThat(storedAfterFirst.get("response_body").toString()).contains(json(first).read("$.id", String.class));
        assertThat(balanceOf(accountId)).isEqualByComparingTo("150.00");
        assertThat(transactionCount(accountId)).isEqualTo(1);
    }

    @Test
    @DisplayName("payload diferente com a mesma chave e rejeitado sem tocar no registro concluido")
    void shouldKeepStoredResponseWhenKeyIsReusedWithDifferentPayload() {
        String accountId = createAccount("Holder de Teste");
        String key = UUID.randomUUID().toString();

        movement(accountId, "CREDIT", "150.00", key);
        Map<String, Object> stored = idempotencyRecord(key);
        ResponseEntity<String> conflicting = movement(accountId, "CREDIT", "999.00", key);

        assertThat(conflicting.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
        assertThat(idempotencyRecord(key)).isEqualTo(stored);
        assertThat(balanceOf(accountId)).isEqualByComparingTo("150.00");
        assertThat(transactionCount(accountId)).isEqualTo(1);
    }

    @Test
    @DisplayName("a chave tem escopo global: a mesma chave em outra conta e rejeitada")
    void shouldRejectSameKeyOnAnotherAccount() {
        String firstAccount = createAccount("Holder A");
        String secondAccount = createAccount("Holder B");
        String key = UUID.randomUUID().toString();

        ResponseEntity<String> first = movement(firstAccount, "CREDIT", "150.00", key);
        ResponseEntity<String> second = movement(secondAccount, "CREDIT", "150.00", key);

        assertThat(first.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(second.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
        assertThat(balanceOf(firstAccount)).isEqualByComparingTo("150.00");
        assertThat(balanceOf(secondAccount)).isEqualByComparingTo("0.00");
        assertThat(transactionCount(secondAccount)).isZero();
    }

    @Test
    @DisplayName("chaves diferentes na mesma conta sao movimentacoes independentes")
    void shouldApplyDifferentKeysIndependently() {
        String accountId = createAccount("Holder de Teste");

        ResponseEntity<String> first = movement(accountId, "CREDIT", "150.00", UUID.randomUUID().toString());
        ResponseEntity<String> second = movement(accountId, "CREDIT", "150.00", UUID.randomUUID().toString());

        assertThat(first.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(second.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(json(second).read("$.id", String.class)).isNotEqualTo(json(first).read("$.id", String.class));
        assertThat(balanceOf(accountId)).isEqualByComparingTo("300.00");
        assertThat(transactionCount(accountId)).isEqualTo(2);
    }

    @Test
    @DisplayName("movimentacao rejeitada desfaz a reserva da chave junto com o resto")
    void shouldRollBackReservationWhenMovementFails() {
        String accountId = createAccount("Holder de Teste");
        String key = UUID.randomUUID().toString();

        ResponseEntity<String> response = movement(accountId, "DEBIT", "10.00", key);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
        assertThat(idempotencyRecordCount(key)).isZero();
        assertThat(transactionCount(accountId)).isZero();
        assertThat(balanceOf(accountId)).isEqualByComparingTo("0.00");
    }

    @Test
    @DisplayName("depois de um rollback, a mesma chave pode ser processada de novo")
    void shouldProcessRetryAfterRollback() {
        String accountId = createAccount("Holder de Teste");
        String key = UUID.randomUUID().toString();

        ResponseEntity<String> rejected = movement(accountId, "DEBIT", "10.00", key);
        movement(accountId, "CREDIT", "50.00", UUID.randomUUID().toString());
        ResponseEntity<String> retry = movement(accountId, "DEBIT", "10.00", key);

        assertThat(rejected.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
        assertThat(retry.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(json(retry).read("$.balanceAfter", BigDecimal.class)).isEqualByComparingTo("40.00");
        assertThat(balanceOf(accountId)).isEqualByComparingTo("40.00");
        assertThat(transactionCount(accountId)).isEqualTo(2);
        assertThat(idempotencyRecordCount(key)).isEqualTo(1);
    }
}
