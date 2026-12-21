package com.luanleal.ledger.transaction;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;

import java.math.BigDecimal;
import java.math.RoundingMode;

public record TransactionRequest(

        @NotNull(message = "O tipo é obrigatório: CRÉDITO ou DÉBITO")
        TransactionType type,

        @NotNull(message = "O valor é obrigatório")
        @DecimalMin(value = "0.01", message = "O valor minimo é 0.01")
        @Digits(integer = 17, fraction = 2, message = "O valor deve ter no máximo 2 casas decimais")
        BigDecimal amount
) {

    /**
     * Mesma requisicao com o valor na escala monetaria (2 casas): 10, 10.0 e
     * 10.00 passam a ser a mesma requisicao. UNNECESSARY falha em vez de
     * arredondar; o @Digits ja garante que isso nao acontece com entrada valida.
     */
    public TransactionRequest normalized() {
        return new TransactionRequest(type, amount.setScale(2, RoundingMode.UNNECESSARY));
    }
}
