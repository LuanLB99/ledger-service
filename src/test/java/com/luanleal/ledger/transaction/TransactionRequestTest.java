package com.luanleal.ledger.transaction;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("Normalizacao monetaria da requisicao")
class TransactionRequestTest {

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"10", "10.0", "10.00"})
    @DisplayName("Valores equivalentes viram a mesma requisicao, com escala 2")
    void equivalentAmountsNormalizeToTheSameRequest(String amount) {
        TransactionRequest normalized = new TransactionRequest(TransactionType.CREDIT, new BigDecimal(amount)).normalized();

        assertThat(normalized).isEqualTo(new TransactionRequest(TransactionType.CREDIT, new BigDecimal("10.00")));
        assertThat(normalized.amount().scale()).isEqualTo(2);
    }

    // Compatibilidade: registros gravados antes da correcao com valor ja em
    // escala 2 continuam produzindo o mesmo hash.
    @Test
    @DisplayName("Requisicao ja em escala 2 nao muda ao ser normalizada")
    void scaleTwoRequestIsUnchanged() {
        TransactionRequest request = new TransactionRequest(TransactionType.DEBIT, new BigDecimal("150.00"));

        assertThat(request.normalized()).isEqualTo(request);
    }

    @Test
    @DisplayName("Valor com mais de 2 casas significativas nao e arredondado em silencio")
    void excessivePrecisionIsNotRounded() {
        TransactionRequest request = new TransactionRequest(TransactionType.CREDIT, new BigDecimal("10.001"));

        assertThatThrownBy(request::normalized).isInstanceOf(ArithmeticException.class);
    }
}
