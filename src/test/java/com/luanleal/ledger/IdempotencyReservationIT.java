package com.luanleal.ledger;

import com.luanleal.ledger.idempotency.IdempotencyService;
import com.luanleal.ledger.shared.exception.RequestInProgressException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;

/**
 * LED-001 e LED-003: cenarios de corrida na reserva da chave, com a ordem de
 * execucao controlada por latches em volta de {@link IdempotencyService#reserve}.
 * Originado do ReviewIT anexado a revisao da M2.1.
 */
class IdempotencyReservationIT extends AbstractApiIT {

    private static final long TIMEOUT_SECONDS = 15;

    @SpyBean
    IdempotencyService idempotencyService;

    @Autowired
    TransactionTemplate transactionTemplate;

    @Test
    @DisplayName("requisicao atrasada que reserva depois da concorrente concluir devolve a resposta original")
    void shouldReplayWhenDelayedRequestReservesAfterWinnerCompleted() throws Exception {
        String accountId = createAccount("Race");
        String key = UUID.randomUUID().toString();
        CountDownLatch paused = new CountDownLatch(1);
        CountDownLatch resume = new CountDownLatch(1);
        AtomicBoolean first = new AtomicBoolean(true);

        // A primeira chamada para antes da reserva; so continua depois que a
        // vencedora ja commitou movimentacao e resposta.
        doAnswer(call -> {
            if (first.getAndSet(false)) {
                paused.countDown();
                if (!resume.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                    throw new AssertionError("Timeout aguardando a vencedora");
                }
            }
            return call.callRealMethod();
        }).when(idempotencyService).reserve(eq(key), anyString());

        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<ResponseEntity<String>> delayed =
                    pool.submit(() -> movement(accountId, "CREDIT", "150.00", key));
            ResponseEntity<String> winner;
            try {
                assertThat(paused.await(10, TimeUnit.SECONDS)).isTrue();
                winner = movement(accountId, "CREDIT", "150.00", key);
            } finally {
                resume.countDown();
            }
            ResponseEntity<String> late = delayed.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);

            assertThat(winner.getStatusCode()).isEqualTo(HttpStatus.CREATED);
            assertThat(late.getStatusCode()).isEqualTo(HttpStatus.CREATED);
            assertSameTransaction(late, winner);
            assertThat(idempotencyRecord(key).get("response_body").toString())
                    .contains(json(winner).read("$.id", String.class));
            assertThat(transactionCount(accountId)).isEqualTo(1);
            assertThat(balanceOf(accountId)).isEqualByComparingTo("150.00");
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("colisao com reserva em andamento espera o commit da vencedora e devolve a resposta original")
    void shouldWaitForInFlightReservationAndReplay() throws Exception {
        String accountId = createAccount("Race");
        String key = UUID.randomUUID().toString();
        CountDownLatch reserved = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicBoolean holderChosen = new AtomicBoolean(false);

        // Quem adquirir a reserva para logo depois do INSERT, com a linha ainda
        // nao commitada, segurando a chave.
        doAnswer(call -> {
            boolean acquired = (boolean) call.callRealMethod();
            if (acquired && holderChosen.compareAndSet(false, true)) {
                reserved.countDown();
                if (!release.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                    throw new AssertionError("Timeout aguardando liberacao");
                }
            }
            return acquired;
        }).when(idempotencyService).reserve(eq(key), anyString());

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<ResponseEntity<String>> holder;
            Future<ResponseEntity<String>> contender;
            try {
                holder = pool.submit(() -> movement(accountId, "CREDIT", "150.00", key));
                assertThat(reserved.await(10, TimeUnit.SECONDS)).isTrue();

                contender = pool.submit(() -> movement(accountId, "CREDIT", "150.00", key));
                // Prova de que a concorrente esta bloqueada no INSERT ... ON CONFLICT
                // pela linha nao commitada, e nao recebeu 409 de imediato.
                awaitCondition(this::someoneWaitsOnIdempotencyInsert);
                assertThat(contender.isDone()).isFalse();
            } finally {
                release.countDown();
            }

            ResponseEntity<String> first = holder.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
            ResponseEntity<String> second = contender.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);

            assertThat(first.getStatusCode()).isEqualTo(HttpStatus.CREATED);
            assertThat(second.getStatusCode()).isEqualTo(HttpStatus.CREATED);
            assertSameTransaction(second, first);
            assertThat(transactionCount(accountId)).isEqualTo(1);
            assertThat(balanceOf(accountId)).isEqualByComparingTo("150.00");
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("ausencia da reserva na conclusao falha a requisicao e desfaz a movimentacao")
    void shouldFailAndRollBackWhenReservationIsMissingOnCompletion() {
        String accountId = createAccount("Holder de Teste");
        String key = UUID.randomUUID().toString();
        // Simula uma reserva "adquirida" que nao gravou nada.
        doReturn(true).when(idempotencyService).reserve(eq(key), anyString());

        ResponseEntity<String> response = movement(accountId, "CREDIT", "150.00", key);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
        assertThat(balanceOf(accountId)).isEqualByComparingTo("0.00");
        assertThat(transactionCount(accountId)).isZero();
        assertThat(idempotencyRecordCount(key)).isZero();
    }

    @Test
    @DisplayName("violacao de integridade na reserva propaga como erro de persistencia, nao como 409")
    void shouldNotDisguiseIntegrityViolationAsConflict() {
        // 256 caracteres estoura VARCHAR(255): SQLState 22001. A validacao da API
        // impede esse caso; aqui ele e forcado direto no servico.
        String key = "k".repeat(256);

        assertThatThrownBy(() -> transactionTemplate.executeWithoutResult(
                status -> idempotencyService.reserve(key, "h".repeat(64))))
                .isInstanceOf(DataIntegrityViolationException.class)
                .isNotInstanceOf(RequestInProgressException.class);
        assertThat(idempotencyRecordCount(key)).isZero();
    }

    @Test
    @DisplayName("reserva fora de uma transacao e recusada")
    void shouldRequireSurroundingTransaction() {
        String key = UUID.randomUUID().toString();

        assertThatThrownBy(() -> idempotencyService.reserve(key, "h".repeat(64)))
                .isInstanceOf(IllegalTransactionStateException.class);
        assertThat(idempotencyRecordCount(key)).isZero();
    }

    private void assertSameTransaction(ResponseEntity<String> replay, ResponseEntity<String> original) {
        assertThat(json(replay).read("$.id", String.class)).isEqualTo(json(original).read("$.id", String.class));
        assertThat(json(replay).read("$.amount", BigDecimal.class))
                .isEqualByComparingTo(json(original).read("$.amount", BigDecimal.class));
        assertThat(json(replay).read("$.balanceAfter", BigDecimal.class))
                .isEqualByComparingTo(json(original).read("$.balanceAfter", BigDecimal.class));
        assertThat(json(replay).read("$.createdAt", String.class))
                .isEqualTo(json(original).read("$.createdAt", String.class));
    }

    private boolean someoneWaitsOnIdempotencyInsert() {
        Long waiting = jdbc.queryForObject("""
                select count(*) from pg_stat_activity
                where wait_event_type = 'Lock'
                  and query ilike '%insert into idempotency_records%'""", Long.class);
        return waiting != null && waiting > 0;
    }

    // Espera por uma condicao observavel, com prazo; o intervalo entre consultas
    // nao e o mecanismo de sincronizacao.
    private static void awaitCondition(BooleanSupplier condition) throws InterruptedException {
        Instant deadline = Instant.now().plus(Duration.ofSeconds(10));
        while (!condition.getAsBoolean()) {
            if (Instant.now().isAfter(deadline)) {
                throw new AssertionError("Condicao nao atingida em 10s");
            }
            Thread.sleep(20);
        }
    }
}
