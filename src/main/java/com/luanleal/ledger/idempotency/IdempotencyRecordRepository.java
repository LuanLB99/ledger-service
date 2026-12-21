package com.luanleal.ledger.idempotency;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;

public interface IdempotencyRecordRepository extends JpaRepository<IdempotencyRecord, String> {

    /**
     * Reserva a chave numa unica instrucao: devolve 1 se esta transacao criou o
     * registro e 0 se a chave ja existia.
     *
     * <p>Nao usar save(): com ID atribuido, o Spring Data trata a entidade como
     * existente e chama merge(), que carrega o registro de outra requisicao e o
     * sobrescreve com UPDATE, passando por cima da primary key.
     *
     * <p>Sob READ COMMITTED, se outra transacao inseriu a mesma chave e ainda nao
     * terminou, o PostgreSQL espera por ela: depois do commit devolve 0, depois
     * de um rollback insere e devolve 1. Por isso a colisao nao e sinonimo de 409.
     *
     * <p>MANDATORY: a reserva so faz sentido na mesma transacao da movimentacao,
     * para que um rollback libere a chave junto com o resto.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    @Modifying
    @Query(value = """
            INSERT INTO idempotency_records (idempotency_key, request_hash, created_at)
            VALUES (:key, :requestHash, :createdAt)
            ON CONFLICT (idempotency_key) DO NOTHING
            """, nativeQuery = true)
    int insertIfAbsent(@Param("key") String key,
                       @Param("requestHash") String requestHash,
                       @Param("createdAt") Instant createdAt);
}
