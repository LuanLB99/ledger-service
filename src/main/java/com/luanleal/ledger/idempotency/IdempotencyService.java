package com.luanleal.ledger.idempotency;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.luanleal.ledger.shared.exception.IdempotencyKeyReuseException;
import com.luanleal.ledger.shared.exception.RequestInProgressException;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;


@Service
public class IdempotencyService {

    private final IdempotencyRecordRepository repository;
    private final ObjectMapper objectMapper;

    public IdempotencyService(IdempotencyRecordRepository repository, ObjectMapper objectMapper) {
        this.repository = repository;
        this.objectMapper = objectMapper;
    }

    public String hash(Object... parts) {
        try {
            StringBuilder raw = new StringBuilder();
            for (Object part : parts) {
                raw.append(objectMapper.writeValueAsString(part)).append('|');
            }
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest(raw.toString().getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(bytes);
        } catch (JsonProcessingException | NoSuchAlgorithmException e) {
            throw new IllegalStateException("Falha ao calcular o hash da requisicao", e);
        }
    }

    /**
     * Tenta reservar a chave na transacao corrente.
     *
     * @return true se a reserva foi adquirida e a operacao deve ser executada;
     *         false se a chave ja pertence a uma transacao concluida.
     */
    public boolean reserve(String key, String requestHash) {
        return repository.insertIfAbsent(key, requestHash, Instant.now()) == 1;
    }

    /**
     * Resolve uma chave que nao pode ser reservada: devolve a resposta original,
     * ou rejeita se o payload diverge ou se ainda nao ha resposta registrada.
     */
    public <T> T replay(String key, String requestHash, Class<T> type) {
        // Nada desta chave foi carregado antes nesta transacao, entao o findById
        // vai ao banco; em READ COMMITTED a nova instrucao enxerga o registro que
        // a transacao concorrente acabou de commitar.
        IdempotencyRecord record = repository.findById(key)
                .orElseThrow(() -> new IllegalStateException(
                        "A chave '" + key + "' colidiu na reserva, mas o registro nao foi encontrado."));
        if (!record.matches(requestHash)) {
            throw new IdempotencyKeyReuseException(key);
        }
        if (!record.isCompleted()) {
            throw new RequestInProgressException(key);
        }
        return deserialize(record.getResponseBody(), type);
    }

    public void complete(String key, int status, Object response) {
        // Sem a reserva, a resposta nao fica registrada e um replay aplicaria o
        // efeito de novo. Falhar aqui desfaz a movimentacao inteira.
        IdempotencyRecord record = repository.findById(key)
                .orElseThrow(() -> new IllegalStateException(
                        "Reserva de idempotencia ausente ao concluir a chave '" + key + "'."));
        record.complete(status, serialize(response));
    }

    private String serialize(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Falha ao serializar a resposta", e);
        }
    }

    private <T> T deserialize(String body, Class<T> type) {
        try {
            return objectMapper.readValue(body, type);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Falha ao desserializar a resposta armazenada", e);
        }
    }
}
