package com.luanleal.ledger.transaction;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
@RequestMapping("/accounts/{accountId}/transactions")
public class TransactionController {

    private final TransactionService transactionService;

    public TransactionController(TransactionService transactionService) {
        this.transactionService = transactionService;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public TransactionResponse create(@PathVariable UUID accountId,
                                      // Sem trim nem outra normalizacao: a chave e comparada exatamente
                                      // como chegou, para nao fundir chaves distintas do cliente. O limite
                                      // acompanha a coluna VARCHAR(255).
                                      @RequestHeader("Idempotency-Key")
                                      @NotBlank(message = "Idempotency-Key nao pode ser vazia")
                                      @Size(max = 255, message = "Idempotency-Key deve ter no maximo 255 caracteres")
                                      String idempotencyKey,
                                      @Valid @RequestBody TransactionRequest request) {
        return transactionService.execute(accountId, idempotencyKey, request);
    }

    @GetMapping
    public Page<TransactionResponse> statement(@PathVariable UUID accountId,
                                               @PageableDefault(size = 20) Pageable pageable) {
        return transactionService.statement(accountId, pageable);
    }
}
