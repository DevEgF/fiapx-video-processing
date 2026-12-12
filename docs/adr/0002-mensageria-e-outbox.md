# ADR 0002: RabbitMQ com filas quorum, outbox no video-service e topologia na infraestrutura

- **Estado:** aceita
- **Data:** 29/11/2026; policy de entregas acrescentada em 30/11/2026

## Contexto

O sistema não pode perder um pedido aceito, nem em pico nem com o broker fora do ar (requisito F2). O processamento de vídeo é
lento, então precisa sair da requisição HTTP. Um evento publicado depois do `commit` pode se perder se o processo cair entre os dois
passos, e um evento publicado antes pode anunciar um pedido que nunca foi gravado.

## Decisão

1. **RabbitMQ com filas quorum e duráveis.** O trabalho vai em `video.process`, com `x-delivery-limit: 2`, que produz no máximo
   **3 entregas** (medido no RabbitMQ 4.2.9: o limite N dá N+1 entregas). Esgotadas as entregas, a mensagem vai pelo exchange
   `fiapx.video.dlx` para `video.process.dlq`, de onde o `video-service` marca o vídeo como `FAILED`. `video.notification`
   segue a mesma regra, com `video.notification.dlq`.
2. **Outbox no `video-service`.** O envio grava o objeto e, em uma única transação, o vídeo `QUEUED` e uma linha de `outbox`.
   Só então responde 202. Um relé publica as linhas pendentes (a cada 1 s, em lotes de 50, com confirmação do broker) e só
   marca como publicada a linha confirmada, com `FOR UPDATE SKIP LOCKED` para as duas réplicas não publicarem a mesma.
   O resultado é entrega "pelo menos uma vez"; os consumidores são idempotentes.
3. **Policy sem limite de entregas** (`eventos-sem-limite-de-entregas`, `delivery-limit: -1`) em `video.status` e
   `video.process.dlq`. O padrão do broker para fila quorum é 20 devoluções e depois **descarta** a mensagem; essas filas
   carregam o estado final do vídeo e as mensagens mortas, e perdê-las numa queda longa do banco deixaria o vídeo preso. É policy e
   não argumento de fila porque o RabbitMQ não altera argumentos de fila existente. Mensagem inválida não entra em laço, porque o
   consumidor a rejeita sem devolvê-la.
4. **A topologia é da infraestrutura** ([`definitions.json`](../../infra/k8s/base/rabbitmq/definitions.json)), não dos serviços:
   a fila existe antes do primeiro envio, mesmo sem worker no ar, e os testes carregam o mesmo arquivo.
5. **A prontidão do `video-service` não depende do RabbitMQ.** Com o broker fora, as réplicas continuam aceitando envios e o
   outbox publica quando ele volta.

## Consequências

- Bom: um pedido aceito sempre tem objeto e evento; broker fora não perde pedido (provado em `pico.py` com o RabbitMQ parado).
- Bom: a regra "3 entregas" e a fila morta isolam uma mensagem problemática sem travar as outras.
- Ruim: o outbox acrescenta uma tabela, um relé e uma latência de até cerca de 1 s antes de publicar.
- Ruim: sem limite de entregas, um banco fora para sempre deixa a mensagem girando (com aviso no log a cada cerca de 15 s).
- Ruim: uma entrega abandonada por queda de conexão também conta para o limite, e uma queda brusca pode contar 2 (ver
  [arquitetura](../arquitetura.md#6-topologia-de-mensageria)).

## Alternativas consideradas

- **Publicar direto depois do `commit`:** mais simples, mas perde o evento se o processo cair entre os dois passos.
- **Kafka:** forte para fluxos de alto volume, mas a reentrega limitada por mensagem e o isolamento de uma mensagem
  problemática exigiriam montar à mão tópicos de repetição e de mensagens mortas, e é mais pesado de operar para este
  volume. Perdeu para o RabbitMQ, já dominado pelo grupo.
- **Cada serviço declarar as suas filas:** a fila só existiria depois do primeiro serviço subir. Perdeu para a topologia central.
- **`x-delivery-limit` como argumento também nas filas de eventos:** exigiria apagar e recriar as filas para mudar. Perdeu para a policy.
