# Ledger Service

API de contas, créditos, débitos e consulta de saldo em Java 21, Spring Boot e PostgreSQL. O projeto explora dois problemas de sistemas financeiros: repetição de requisições e movimentações concorrentes na mesma conta.

![Status](https://img.shields.io/badge/status-em_desenvolvimento-yellow?style=flat-square)
![Java](https://img.shields.io/badge/Java-21-ED8B00?style=flat-square&logo=openjdk&logoColor=white)
![Spring Boot](https://img.shields.io/badge/Spring_Boot-3.x-6DB33F?style=flat-square&logo=springboot&logoColor=white)
![PostgreSQL](https://img.shields.io/badge/PostgreSQL-4169E1?style=flat-square&logo=postgresql&logoColor=white)
![Docker](https://img.shields.io/badge/Docker-2496ED?style=flat-square&logo=docker&logoColor=white)

---

## Estado do projeto

| Etapa | Funcionalidade |
| --- | --- |
| Implementado | Criação de contas, consulta de saldo e movimentações de crédito e débito |
| Implementado | Rejeição de débitos sem saldo, idempotência na API e bloqueio pessimista por conta |
| Em validação | Extrato paginado. O endpoint existe e ainda faltam testes de ordenação e consistência entre páginas |
| Planejado | Transactional Outbox, publicação no SQS e deduplicação no consumidor |
| Planejado | Assinaturas de webhooks, entrega com HMAC, retentativas com backoff, DLQ e auditoria de entregas |

## Como uma movimentação funciona

1. A API valida a requisição. A `Idempotency-Key` é obrigatória, não pode ser vazia e tem no máximo 255 caracteres. Ela é comparada exatamente como chega, sem normalização, e vale para todas as contas.
2. O serviço calcula um hash da conta e dos dados da requisição, com o valor na escala de duas casas. Assim, `10`, `10.0` e `10.00` são a mesma requisição.
3. O serviço tenta reservar a chave com `INSERT ... ON CONFLICT DO NOTHING`. Só quem insere a linha executa a operação.
4. Se a chave já existe, a resposta original é devolvida. A reutilização com conteúdo diferente é rejeitada com 422. Se outra requisição com a mesma chave ainda está em andamento, o PostgreSQL faz a segunda esperar o commit da primeira, e ela recebe a resposta original, em vez de um erro imediato.
5. Para uma nova operação, o serviço obtém um bloqueio de escrita na conta. A conta aplica o crédito, respeitando o saldo máximo de `99999999999999999.99`, ou valida o saldo antes do débito. O serviço grava a movimentação com o saldo resultante e registra a resposta da operação na mesma transação do PostgreSQL. Qualquer falha desfaz tudo, inclusive a reserva da chave, e uma nova tentativa com a mesma chave é processada normalmente.

O bloqueio serializa as alterações na mesma conta. Isso simplifica a consistência do saldo, mas pode aumentar a espera quando há muitas requisições concorrentes para uma conta.

- [Serviço de movimentações](src/main/java/com/luanleal/ledger/transaction/TransactionService.java)
- [Controle de idempotência](src/main/java/com/luanleal/ledger/idempotency/IdempotencyService.java)
- [Esquema do banco](src/main/resources/db/migration/V1__initial_schema.sql)

## Como rodar

```bash
git clone https://github.com/LuanLB99/ledger-service.git
cd ledger-service
docker compose up
```

A API sobe em `http://localhost:8080`, com PostgreSQL provisionado. O LocalStack está declarado no `docker-compose.yml` mas comentado — entra quando a outbox e o publisher existirem.

```bash
# Criar conta
curl -X POST http://localhost:8080/accounts \
  -H "Content-Type: application/json" \
  -d '{"holder": "Luan Leal"}'

# Substitua {id} pelo identificador da conta criada.\n# Creditar (repita o comando: o saldo não muda na segunda vez)
curl -X POST http://localhost:8080/accounts/{id}/transactions \
  -H "Content-Type: application/json" \
  -H "Idempotency-Key: 7f3e9a1c-4b2d-4e8f-9a1c-2d4e8f9a1c2d" \
  -d '{"type": "CREDIT", "amount": 150.00}'
```

Rodar os testes. As duas faixas são separadas de propósito:

```bash
./mvnw test
```

Faixa rápida: testes unitários de domínio. Sem Spring, sem Docker, poucos segundos.

```bash
./mvnw verify
```

Faixa completa: adiciona os testes de integração ponta a ponta, com PostgreSQL real via Testcontainers. Requer Docker.

---


## Consultas

Substitua `{id}` pelo identificador retornado na criação da conta.

- `GET /accounts/{id}` consulta a conta e o saldo.
- `GET /accounts/{id}/transactions?page=0&size=10` consulta a primeira página do extrato.

## Testes

A [suíte](src/test/java) inclui testes unitários do domínio e testes de integração com PostgreSQL via Testcontainers. Os testes de integração verificam o JSON devolvido pela API para detectar mudanças no contrato.

### Cenários cobertos hoje

- Requisição repetida com a mesma `Idempotency-Key` retorna a resposta original sem novo efeito e sem reescrever o registro
- Duas requisições **simultâneas** com a mesma chave aplicam o efeito uma única vez, inclusive nos casos de ordem controlada: uma requisição que reserva depois da concorrente concluir e outra que espera uma reserva ainda não commitada
- `10`, `10.0` e `10.00` com a mesma chave são a mesma requisição. Valor, tipo ou conta diferentes são rejeitados
- Movimentações concorrentes na mesma conta não causam lost update, e débitos concorrentes acima do saldo são recusados na quantidade exata
- Débito acima do saldo e crédito acima do saldo máximo são recusados **e o saldo permanece intacto**
- Movimentação rejeitada desfaz a reserva da chave, e uma nova tentativa com a mesma chave é processada
- Movimentação em conta inexistente é recusada com 404
- Entrada inválida é recusada com 400 sem efeito no saldo. Isso inclui tipo desconhecido, valor não positivo, mais de duas casas decimais e `Idempotency-Key` ausente, vazia ou com mais de 255 caracteres
- Erros seguem RFC 7807, e a resposta chega em UTF-8 até o cliente

### Próxima etapa

Validar a ordenação do extrato quando duas movimentações têm o mesmo horário. Conferir se há registros repetidos ou ausentes entre páginas e se a sequência de valores de `balanceAfter` é compatível com o saldo final.

## Arquitetura planejada para notificações

A implementação atual termina no banco. Para publicar eventos sem perder uma notificação entre o commit e o envio à fila, o plano é gravar um evento na tabela de outbox na mesma transação da movimentação. Um publicador separado enviará os eventos ao SQS.

```mermaid
flowchart LR
    A[Movimentação] --> B[Saldo e evento na mesma transação]
    B --> C[Outbox]
    C --> D[Publicador]
    D --> E[SQS]
    E --> F[Consumidor idempotente]
    F --> G[Webhook]
```

A entrega poderá ocorrer mais de uma vez. O consumidor precisará reconhecer eventos repetidos sem repetir o efeito. Falhas temporárias de entrega terão retentativas com espera crescente. Após o limite de tentativas, a mensagem seguirá para uma fila de falhas.

## Autor

**Luan Leal** — Desenvolvedor de Software · [LinkedIn](https://www.linkedin.com/in/luanleal99/) · [E-mail](mailto:luanlealboni@gmail.com)
