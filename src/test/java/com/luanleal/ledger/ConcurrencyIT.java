package com.luanleal.ledger;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

class ConcurrencyIT extends AbstractApiIT {

    private static final int CONCURRENT_REQUESTS = 20;
    private static final long TIMEOUT_SECONDS = 60;

    @Test
    @DisplayName("debitos concorrentes na mesma conta nao causam lost update")
    void shouldSerializeConcurrentDebits() throws Exception {
        String accountId = createAccount("Holder de Teste");
        movement(accountId, "CREDIT", "1000.00", UUID.randomUUID().toString());

        List<ResponseEntity<String>> responses = runConcurrently(IntStream.range(0, CONCURRENT_REQUESTS)
                .<Callable<ResponseEntity<String>>>mapToObj(i ->
                        () -> movement(accountId, "DEBIT", "50.00", UUID.randomUUID().toString()))
                .toList());

        assertThat(responses).allSatisfy(r -> assertThat(r.getStatusCode()).isEqualTo(HttpStatus.CREATED));
        assertThat(responses.stream().map(r -> json(r).read("$.id", String.class)).distinct()).hasSize(20);
        // Sem lost update, cada debito viu o saldo deixado pelo anterior: os
        // saldos resultantes sao exatamente 950, 900, ..., 0, sem repeticao.
        assertThat(balancesAfter(responses)).containsExactlyInAnyOrderElementsOf(steps("50.00", 0, 19));
        assertThat(transactionCount(accountId, "DEBIT")).isEqualTo(20);
        // 1000.00 - (20 x 50.00) = 0.00
        assertThat(balanceOf(accountId)).isEqualByComparingTo("0.00");
    }

    @Test
    @DisplayName("debitos concorrentes acima do saldo: exatamente metade passa e o saldo nunca fica negativo")
    void shouldRejectConcurrentDebitsBeyondBalance() throws Exception {
        String accountId = createAccount("Holder de Teste");
        movement(accountId, "CREDIT", "100.00", UUID.randomUUID().toString());

        List<ResponseEntity<String>> responses = runConcurrently(IntStream.range(0, CONCURRENT_REQUESTS)
                .<Callable<ResponseEntity<String>>>mapToObj(i ->
                        () -> movement(accountId, "DEBIT", "10.00", UUID.randomUUID().toString()))
                .toList());

        Map<HttpStatusCode, Long> byStatus = responses.stream()
                .collect(Collectors.groupingBy(ResponseEntity::getStatusCode, Collectors.counting()));
        assertThat(byStatus).containsOnly(
                Map.entry(HttpStatus.CREATED, 10L),
                Map.entry(HttpStatus.UNPROCESSABLE_ENTITY, 10L));

        List<ResponseEntity<String>> accepted = responses.stream()
                .filter(r -> r.getStatusCode().equals(HttpStatus.CREATED))
                .toList();
        assertThat(balancesAfter(accepted)).containsExactlyInAnyOrderElementsOf(steps("10.00", 0, 9));
        assertThat(transactionCount(accountId, "DEBIT")).isEqualTo(10);
        assertThat(jdbc.queryForObject("select min(balance_after) from transactions where account_id = ?",
                BigDecimal.class, UUID.fromString(accountId))).isNotNegative();
        assertThat(balanceOf(accountId)).isEqualByComparingTo("0.00");
    }

    @Test
    @DisplayName("creditos concorrentes com a mesma chave produzem um unico efeito")
    void shouldApplyConcurrentSameKeyCreditsOnce() throws Exception {
        String accountId = createAccount("Holder de Teste");
        String key = UUID.randomUUID().toString();

        List<ResponseEntity<String>> responses = runConcurrently(IntStream.range(0, CONCURRENT_REQUESTS)
                .<Callable<ResponseEntity<String>>>mapToObj(i ->
                        () -> movement(accountId, "CREDIT", "150.00", key))
                .toList());

        // Contrato: a perdedora recebe a resposta original (201) ou, se ainda nao
        // houver resposta concluida, 409. Nenhuma outra saida e aceitavel.
        assertThat(responses).allSatisfy(r -> assertThat(r.getStatusCode())
                .isIn(HttpStatus.CREATED, HttpStatus.CONFLICT));
        List<ResponseEntity<String>> succeeded = responses.stream()
                .filter(r -> r.getStatusCode().equals(HttpStatus.CREATED))
                .toList();
        assertThat(succeeded).isNotEmpty();
        assertThat(succeeded.stream().map(r -> json(r).read("$.id", String.class)).distinct()).hasSize(1);
        assertThat(balancesAfter(succeeded)).allSatisfy(b -> assertThat(b).isEqualByComparingTo("150.00"));

        String transactionId = json(succeeded.get(0)).read("$.id", String.class);
        assertThat(idempotencyRecord(key).get("response_body").toString()).contains(transactionId);
        assertThat(transactionCount(accountId)).isEqualTo(1);
        assertThat(balanceOf(accountId)).isEqualByComparingTo("150.00");
    }

    @Test
    @DisplayName("movimentacoes concorrentes em contas diferentes nao se afetam")
    void shouldKeepAccountsIndependentUnderConcurrency() throws Exception {
        int accounts = 4;
        int creditsPerAccount = 5;
        List<String> accountIds = IntStream.range(0, accounts)
                .mapToObj(i -> createAccount("Holder " + i))
                .toList();

        // Valor distinto por conta: um efeito cruzado apareceria no saldo final.
        List<Callable<ResponseEntity<String>>> calls = new ArrayList<>();
        for (int i = 0; i < accounts; i++) {
            String accountId = accountIds.get(i);
            String amount = (i + 1) + ".00";
            for (int j = 0; j < creditsPerAccount; j++) {
                calls.add(() -> movement(accountId, "CREDIT", amount, UUID.randomUUID().toString()));
            }
        }
        Collections.shuffle(calls);

        List<ResponseEntity<String>> responses = runConcurrently(calls);

        assertThat(responses).allSatisfy(r -> assertThat(r.getStatusCode()).isEqualTo(HttpStatus.CREATED));
        Map<String, List<ResponseEntity<String>>> byAccount = responses.stream()
                .collect(Collectors.groupingBy(r -> json(r).read("$.accountId", String.class)));
        assertThat(byAccount).containsOnlyKeys(accountIds);

        for (int i = 0; i < accounts; i++) {
            String accountId = accountIds.get(i);
            String amount = (i + 1) + ".00";
            assertThat(balancesAfter(byAccount.get(accountId)))
                    .containsExactlyInAnyOrderElementsOf(steps(amount, 1, creditsPerAccount));
            assertThat(transactionCount(accountId)).isEqualTo(creditsPerAccount);
            assertThat(balanceOf(accountId))
                    .isEqualByComparingTo(new BigDecimal(amount).multiply(BigDecimal.valueOf(creditsPerAccount)));
        }
    }

    /**
     * Dispara todas as chamadas ao mesmo tempo (barreira) e devolve as respostas.
     * Future.get propaga como ExecutionException qualquer excecao lancada na
     * thread, e o timeout impede que um deadlock trave a suite.
     */
    private List<ResponseEntity<String>> runConcurrently(List<Callable<ResponseEntity<String>>> calls)
            throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(calls.size());
        CyclicBarrier start = new CyclicBarrier(calls.size());
        try {
            List<Future<ResponseEntity<String>>> futures = new ArrayList<>();
            for (Callable<ResponseEntity<String>> call : calls) {
                futures.add(executor.submit(() -> {
                    start.await(TIMEOUT_SECONDS, TimeUnit.SECONDS);
                    return call.call();
                }));
            }
            List<ResponseEntity<String>> responses = new ArrayList<>();
            for (Future<ResponseEntity<String>> future : futures) {
                responses.add(future.get(TIMEOUT_SECONDS, TimeUnit.SECONDS));
            }
            return responses;
        } finally {
            executor.shutdownNow();
            executor.awaitTermination(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        }
    }

    private List<BigDecimal> balancesAfter(List<ResponseEntity<String>> responses) {
        return responses.stream()
                .map(r -> json(r).read("$.balanceAfter", BigDecimal.class))
                .toList();
    }

    /** {@code step * from}, ..., {@code step * to}, com escala 2. */
    private static List<BigDecimal> steps(String step, int from, int to) {
        BigDecimal unit = new BigDecimal(step);
        return IntStream.rangeClosed(from, to)
                .mapToObj(i -> unit.multiply(BigDecimal.valueOf(i)))
                .toList();
    }
}
