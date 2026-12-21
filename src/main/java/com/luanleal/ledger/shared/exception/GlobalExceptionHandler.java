package com.luanleal.ledger.shared.exception;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;

import java.util.stream.Collectors;


@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(DomainException.class)
    public ProblemDetail handleDomain(DomainException ex) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(ex.getStatus(), ex.getMessage());
        problem.setTitle(ex.getClass().getSimpleName().replace("Exception", ""));
        return problem;
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ProblemDetail handleValidation(MethodArgumentNotValidException ex) {
        String detail = ex.getBindingResult().getFieldErrors().stream()
                .map(error -> error.getField() + ": " + error.getDefaultMessage())
                .collect(Collectors.joining("; "));

        return badRequest(detail);
    }

    // Restricoes declaradas direto em parametros do controller (como o header
    // Idempotency-Key) passam pela validacao de metodo nativa do Spring MVC 6.1,
    // que reporta HandlerMethodValidationException. FieldError cobre o caso de o
    // corpo @Valid ser validado na mesma passada.
    @ExceptionHandler(HandlerMethodValidationException.class)
    public ProblemDetail handleMethodValidation(HandlerMethodValidationException ex) {
        String detail = ex.getAllErrors().stream()
                .map(error -> error instanceof FieldError fieldError
                        ? fieldError.getField() + ": " + fieldError.getDefaultMessage()
                        : error.getDefaultMessage())
                .collect(Collectors.joining("; "));
        return badRequest(detail);
    }

    @ExceptionHandler(MissingRequestHeaderException.class)
    public ProblemDetail handleMissingHeader(MissingRequestHeaderException ex) {
        return badRequest("Header obrigatorio ausente: " + ex.getHeaderName());
    }

    private ProblemDetail badRequest(String detail) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, detail);
        problem.setTitle("Requisicao inválida");
        return problem;
    }

    // Erro de persistencia que a validacao e as regras de dominio deveriam ter
    // impedido: e falha do servico, nao conflito de negocio. O detalhe (SQLState,
    // SQL, constraint) fica no log; o cliente recebe uma mensagem generica.
    @ExceptionHandler(DataAccessException.class)
    public ProblemDetail handleUnexpectedPersistenceFailure(DataAccessException ex) {
        log.error("Falha inesperada de persistencia", ex);
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.INTERNAL_SERVER_ERROR,
                "Nao foi possivel concluir a operacao. Nenhuma alteracao foi aplicada.");
        problem.setTitle("Erro interno");
        return problem;
    }
}
