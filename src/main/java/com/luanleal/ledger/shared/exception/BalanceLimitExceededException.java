package com.luanleal.ledger.shared.exception;

import org.springframework.http.HttpStatus;

import java.math.BigDecimal;

public class BalanceLimitExceededException extends DomainException {

    public BalanceLimitExceededException(BigDecimal balance, BigDecimal requested, BigDecimal limit) {
        super(HttpStatus.UNPROCESSABLE_ENTITY,
                "O credito excede o saldo maximo permitido. Saldo atual: " + balance
                        + ", solicitado: " + requested + ", limite: " + limit);
    }
}
