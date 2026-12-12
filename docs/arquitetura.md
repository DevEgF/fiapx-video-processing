# Arquitetura

Este documento explica como o sistema de processamento de vídeos da FIAP X é organizado, por que foi organizado assim e o
que acontece quando algo falha. Os números citados existem no código, nos manifestos ou em uma medição indicada. O modelo
de dados está em [banco-de-dados.md](banco-de-dados.md) e as decisões em [adr/](adr/).

## 1. Visão geral

O usuário se cadastra, entra, envia um ou mais vídeos e acompanha o estado de cada um. Para cada vídeo, o sistema extrai um
quadro por segundo (PNG), compacta tudo em um `.zip` e deixa o arquivo disponível para download. Se o processamento falha, o
usuário recebe um e-mail.

São quatro serviços Kotlin/Spring Boot que não compartilham código (identidade, vídeos, processamento e notificação), uma
borda nginx que serve a tela e roteia `/api`, e a plataforma: PostgreSQL (um banco por serviço), RabbitMQ, armazenamento
compatível com S3 e um servidor SMTP de teste. O envio só é aceito (HTTP 202) depois de gravar o arquivo, o pedido e o evento
de processamento, e o trabalho é distribuído por uma fila que faz a escala dos workers. Tudo roda em um cluster kind local.

## 2. Requisitos do enunciado e onde cada um é atendido

| # | Requisito | Solução | Evidência |
|---|---|---|---|
| F1 | Processar mais de um vídeo ao mesmo tempo | Cada pod do worker tem 2 consumidores ([`app.worker.concurrency`](../services/processing-worker/src/main/resources/application.properties)) e o KEDA escala de 1 a 4 pods ([`scaledobject.yaml`](../infra/k8s/scaling/scaledobject.yaml)) | [`e2e/pico.py`](../e2e/pico.py): 40 vídeos, pico de 4 réplicas ([seção 8](#8-escala-e-teste-de-pico)); [`WorkerFlowIT`](../services/processing-worker/src/test/kotlin/com/fiapx/worker/WorkerFlowIT.kt) |
| F2 | Não perder requisição em picos | Aceite só depois de gravar objeto, pedido e evento na mesma transação (outbox); fila durável com reentrega e fila de mensagens mortas; recusa explícita (503 com `Retry-After`) acima da capacidade de envio | [`UploadVideoUseCase`](../services/video-service/src/main/kotlin/com/fiapx/video/application/UploadVideoUseCase.kt), [`OutboxRelayIT`](../services/video-service/src/test/kotlin/com/fiapx/video/infrastructure/messaging/OutboxRelayIT.kt), [`UploadAdmissionHttpTest`](../services/video-service/src/test/kotlin/com/fiapx/video/presentation/UploadAdmissionHttpTest.kt), `pico.py` com o RabbitMQ parado |
| F3 | Protegido por usuário e senha | Cadastro, login e JWT RS256 no [`auth-service`](../services/auth-service/src/main/kotlin/com/fiapx/auth/presentation/AuthController.kt); o `video-service` valida pela chave pública | [`AuthControllerTest`](../services/auth-service/src/test/kotlin/com/fiapx/auth/presentation/AuthControllerTest.kt), [`JwtAuthenticationTest`](../services/video-service/src/test/kotlin/com/fiapx/video/infrastructure/security/JwtAuthenticationTest.kt), passo 9 do [`fluxo_completo.py`](../e2e/fluxo_completo.py) |
| F4 | Listagem de status dos vídeos do usuário | `GET /api/videos`, só os vídeos de quem pede ([`ListVideosUseCase`](../services/video-service/src/main/kotlin/com/fiapx/video/application/ListVideosUseCase.kt)) | [`VideoRepositoryIT`](../services/video-service/src/test/kotlin/com/fiapx/video/infrastructure/persistence/VideoRepositoryIT.kt), passos 7 e 8 do `fluxo_completo.py` |
| F5 | Notificar o usuário em caso de erro | [`notification-service`](../services/notification-service/src/main/kotlin/com/fiapx/notification/application/NotifyFailureUseCase.kt) envia e-mail por SMTP, um por vídeo | [`NotificationFlowIT`](../services/notification-service/src/test/kotlin/com/fiapx/notification/infrastructure/NotificationFlowIT.kt), passos 5 e 6 do `fluxo_completo.py` |
| T1 | Persistir os dados | PostgreSQL com volume (um banco por serviço), objetos no S3, filas duráveis | [banco-de-dados.md](banco-de-dados.md) |
| T2 | Arquitetura que permita escalar | Serviços sem estado, fila, escala automática pelo tamanho da fila | seção 8 |
| T3 | Versionado no GitHub | Repositório `DevEgF/fiapx-video-processing` | — |
| T4 | Testes que garantam a qualidade | Unidade, integração (Testcontainers), BDD ([`features/`](../services/video-service/src/test/resources/features)), ponta a ponta; gate de 80% de linhas por serviço | [`fiapx.service-conventions.gradle.kts`](../buildSrc/src/main/kotlin/fiapx.service-conventions.gradle.kts), job `ci / build` |
| T5 | CI/CD da aplicação | [`ci.yml`](../.github/workflows/ci.yml) (testes, cobertura, Sonar, imagens) e [`deploy.yml`](../.github/workflows/deploy.yml) (deploy no kind por runner próprio) | execuções no GitHub Actions |
| E1 | Documentação da arquitetura | este documento e os [ADRs](adr/) | — |
| E2 | Scripts de criação do banco e de outros recursos | Migrações Flyway, `init-databases.sql`, `definitions.json`, job do bucket | [banco-de-dados.md](banco-de-dados.md#3-onde-estão-os-scripts-e-quem-os-executa) |

O vídeo de apresentação (E4) e o link do repositório (E3) são entregues à parte e não ficam neste repositório.

## 3. Contexto e contêineres

```mermaid
flowchart LR
  U["Usuário"] -->|"HTTP :30090"| E["edge (nginx + tela)"]
  E -->|"/api/auth"| A["auth-service"]
  E -->|"/api/videos"| V["video-service (2 réplicas)"]
  A --> PA[("PostgreSQL: auth")]
  V --> PV[("PostgreSQL: video + outbox")]
  V -->|"grava e lê"| S[("S3: bucket fiapx-videos")]
  V -->|"video.uploaded"| Q{{"RabbitMQ"}}
  Q -->|"video.process"| W["processing-worker (1 a 4 pods)"]
  W -->|"lê o vídeo, grava o zip"| S
  W -->|"video.processing.*"| Q
  Q -->|"video.status e video.process.dlq"| V
  Q -->|"video.notification"| N["notification-service"]
  N --> PN[("PostgreSQL: notification")]
  N -->|"SMTP"| M["Mailpit"]
  K["KEDA"] -.->|"tamanho da fila"| W
  P["Prometheus + Grafana"] -.->|"métricas"| V
```

| Componente | Responsabilidade | Réplicas | Fonte |
|---|---|---|---|
| `edge` | Serve a tela, roteia `/api/auth` e `/api/videos`, devolve erros em JSON; nada do Actuator nem do JWKS sai por ela | 2 | [`edge/`](../edge/nginx.conf) |
| `auth-service` | Cadastro, login, emissão do JWT, chave pública (JWKS) | 1 | [`services/auth-service`](../services/auth-service/src/main/kotlin/com/fiapx/auth) |
| `video-service` | Envio, listagem, download, estado do vídeo, outbox, mensagens mortas | 2 | [`services/video-service`](../services/video-service/src/main/kotlin/com/fiapx/video) |
| `processing-worker` | Baixa o vídeo, extrai os quadros com o ffmpeg, compacta e envia o zip | 1 a 4 (KEDA) | [`services/processing-worker`](../services/processing-worker/src/main/kotlin/com/fiapx/worker) |
| `notification-service` | E-mail de falha, no máximo um por vídeo | 1 | [`services/notification-service`](../services/notification-service/src/main/kotlin/com/fiapx/notification) |

Cada serviço segue as camadas `domain`, `application`, `infrastructure` e `presentation`. O que une os serviços é o contrato
dos eventos, com um exemplo canônico por evento em [`contracts/events/`](../contracts/events); os testes de cada serviço leem esses
mesmos arquivos (por exemplo [`EventContractTest`](../services/processing-worker/src/test/kotlin/com/fiapx/worker/infrastructure/messaging/EventContractTest.kt)).

## 4. Caminho feliz e caminho de erro

```mermaid
sequenceDiagram
  autonumber
  actor U as Usuário
  participant E as edge
  participant V as video-service
  participant S as S3
  participant DB as PostgreSQL (video)
  participant Q as RabbitMQ
  participant W as processing-worker
  participant N as notification-service
  U->>E: POST /api/videos (multipart, com Content-Length)
  E->>V: repassa em fluxo, sem gravar em disco
  V->>S: grava uploads/{id}/source.ext
  V->>DB: grava o vídeo QUEUED e a linha do outbox (uma transação)
  V-->>U: 202 QUEUED
  V->>Q: o relé publica video.uploaded e marca a linha como publicada
  Q->>W: entrega em video.process
  W->>Q: video.processing.started
  W->>S: baixa o vídeo
  alt vídeo válido
    W->>S: grava outputs/{id}/frames.zip
    W->>Q: video.processing.completed
    Q->>V: video.status
    V->>DB: QUEUED ou PROCESSING vira COMPLETED
    U->>V: GET /api/videos/{id}/download
    V->>S: lê o zip e envia em fluxo
  else vídeo inválido, tempo esgotado ou objeto inexistente
    W->>Q: video.processing.failed (com o motivo)
    Q->>V: video.status (o vídeo vira FAILED)
    Q->>N: video.notification
    N->>N: grava a linha (video_id, tipo) e envia o e-mail na mesma transação
  end
```

O envio só tem duas etapas que podem falhar antes da resposta (gravar o objeto, gravar pedido e evento). Se a segunda falha, o
objeto é apagado (melhor esforço) e o cliente recebe 500: um pedido aceito sempre tem objeto e evento
([`UploadVideoUseCase`](../services/video-service/src/main/kotlin/com/fiapx/video/application/UploadVideoUseCase.kt)).
A publicação no RabbitMQ não faz parte da resposta: o relé do outbox publica depois, a cada 1 s, em lotes de até 50 linhas, e
só marca a linha como publicada depois da confirmação do broker ([`OutboxRelay`](../services/video-service/src/main/kotlin/com/fiapx/video/application/OutboxRelay.kt)).
Isso dá entrega "pelo menos uma vez"; os consumidores toleram repetição (seção 7).

Quando o worker esgota as entregas, o caminho é outro: a mensagem vai para `video.process.dlq`, o `video-service` marca o
vídeo como `FAILED` com o motivo "tentativas de processamento esgotadas" e grava o evento `video.processing.failed` no outbox
na mesma transação ([`FailExhaustedVideoUseCase`](../services/video-service/src/main/kotlin/com/fiapx/video/application/FailExhaustedVideoUseCase.kt)),
que leva ao e-mail.

## 5. Estados do vídeo

```mermaid
stateDiagram-v2
  [*] --> QUEUED: envio aceito
  QUEUED --> PROCESSING: started
  QUEUED --> COMPLETED: completed (chegou antes do started)
  QUEUED --> FAILED: failed ou mensagem morta
  PROCESSING --> COMPLETED: completed
  PROCESSING --> FAILED: failed ou mensagem morta
  COMPLETED --> [*]
  FAILED --> [*]
```

A regra é uma só, em [`StatusTransition`](../services/video-service/src/main/kotlin/com/fiapx/video/domain/Video.kt), e o banco a aplica
como atualização condicional ao estado de origem. Evento repetido, atrasado ou depois de um estado final não muda nada
([`VideoStatusTransitionTest`](../services/video-service/src/test/kotlin/com/fiapx/video/domain/VideoStatusTransitionTest.kt),
[`VideoTransitionsIT`](../services/video-service/src/test/kotlin/com/fiapx/video/infrastructure/persistence/VideoTransitionsIT.kt)).

## 6. Topologia de mensageria

A topologia é da infraestrutura e não dos serviços: está em [`definitions.json`](../infra/k8s/base/rabbitmq/definitions.json),
importado pelo [`up.sh`](../infra/local/up.sh). Os serviços não declaram filas (e falham ao subir se uma faltar:
`missing-queues-fatal=true`). O exchange `fiapx.video` é do tipo topic e `fiapx.video.dlx` é direct; todas as filas são quorum e duráveis.

| Fila | Ligada em | Consumidor | Limite de entregas |
|---|---|---|---|
| `video.process` | `fiapx.video` / `video.uploaded` | `processing-worker` | 3 no total (`x-delivery-limit: 2`); depois vai para `video.process.dlq` |
| `video.process.dlq` | `fiapx.video.dlx` / `video.process.dlq` | `video-service` | sem limite (policy) |
| `video.status` | `fiapx.video` / `video.processing.*` | `video-service` | sem limite (policy) |
| `video.notification` | `fiapx.video` / `video.processing.failed` | `notification-service` | 3 no total; depois vai para `video.notification.dlq` |
| `video.notification.dlq` | `fiapx.video.dlx` / `video.notification.dlq` | ninguém (fica para inspeção) | — |

Três fatos medidos no RabbitMQ 4.2.9, que explicam os números:

- `x-delivery-limit: 2` produz **3 entregas** no total: com limite 1, 2 e 3 a mensagem foi entregue 2, 3 e 4 vezes
  (experimento reproduzível em [`infra/local/README.md`](../infra/local/README.md#limite-de-entregas-experimento)).
- O padrão do RabbitMQ para fila quorum sem limite próprio é 20 devoluções, e depois disso, sem exchange de mensagens mortas,
  **o broker descarta a mensagem**. Em `video.status` e `video.process.dlq` isso perderia o estado final de um vídeo numa
  queda longa do banco. Por isso a policy `eventos-sem-limite-de-entregas` (`delivery-limit: -1`) cobre essas duas filas;
  é policy e não argumento de fila porque o RabbitMQ não altera argumentos de fila existente
  ([`TopologyPoliciesTest`](../services/video-service/src/test/kotlin/com/fiapx/video/infrastructure/messaging/TopologyPoliciesTest.kt) passa de 25 devoluções).
- Uma entrega abandonada por queda de conexão **conta** para o limite: com a conexão abortada 3 vezes sem confirmação o
  `x-delivery-count` foi nulo, 1 e 2, não houve quarta entrega e a mensagem foi para a fila morta com motivo `delivery_limit`.
  Quando o outro consumidor do mesmo pod está ocioso, um único abandono pode contar 2, porque o broker entrega a mensagem
  devolvida ao segundo canal antes de removê-lo. O encerramento normal do pod (SIGTERM) não gasta nenhuma entrega, porque o worker drena.

Mensagem malformada não entra em laço: o consumidor a rejeita sem devolvê-la e ela vai para a fila morta na primeira entrega
(motivo `rejected`). Os eventos têm `eventId`, `occurredAt` e `videoId`; os exemplos estão em [`contracts/events/`](../contracts/events).

## 7. O que acontece em cada falha

| Falha | O que acontece | O que o usuário vê | Prova |
|---|---|---|---|
| **Worker encerrado no meio de um vídeo** (rollout, redução da escala, `kubectl delete pod`) | O worker para de aceitar mensagens e termina os vídeos em andamento antes de sair: `shutdown-timeout` de 630 s e `terminationGracePeriodSeconds` de 660 s. Nenhuma entrega é gasta | O vídeo conclui normalmente | Medido: pod com 2 vídeos em andamento saiu em 15 s e os 2 ficaram `COMPLETED`; pod ocioso saiu em 1 s. `pico.py` apaga um pod do worker com a fila cheia (na última rodada, 4 réplicas e 28 vídeos pendentes) e os 40 concluem |
| **Worker morto sem aviso** (queda do nó, `kill -9`) | A conexão cai, a mensagem sem confirmação volta à fila e outro worker a pega. Conta como entrega (pode contar 2, ver seção 6). Esgotadas as 3, vai para `video.process.dlq` | `PROCESSING` por mais tempo; se esgotar, `FAILED` com "tentativas de processamento esgotadas" e e-mail | [`WorkerFlowIT`](../services/processing-worker/src/test/kotlin/com/fiapx/worker/WorkerFlowIT.kt) (morte do worker, `x-delivery-count`), [`DeadLetterListenerTest`](../services/video-service/src/test/kotlin/com/fiapx/video/infrastructure/messaging/DeadLetterListenerTest.kt) |
| **Arquivo com extensão de vídeo e conteúdo inválido** | O ffmpeg sai com erro; o worker publica `failed` com motivo legível e confirma a mensagem (não repete) | `FAILED` com motivo e um e-mail | Passos 5 e 6 do `fluxo_completo.py`, [`ProcessVideoUseCaseTest`](../services/processing-worker/src/test/kotlin/com/fiapx/worker/application/ProcessVideoUseCaseTest.kt) |
| **ffmpeg morto por sinal** (por exemplo falta de memória, código 137) | Tratado como falha repetível (códigos 129 a 159), não como vídeo inválido: a mensagem volta à fila | Igual ao worker morto | [`FfmpegFrameExtractorTest`](../services/processing-worker/src/test/kotlin/com/fiapx/worker/infrastructure/ffmpeg/FfmpegFrameExtractorTest.kt) |
| **Vídeo que passa de 10 minutos de ffmpeg** | O processo e os filhos são encerrados; `failed` com "tempo máximo permitido" | `FAILED` com motivo | `FfmpegFrameExtractorTest` |
| **RabbitMQ fora na hora do envio** | O envio responde 202; o evento fica pendente no outbox e o relé o publica quando o broker volta. A prontidão do `video-service` não depende do RabbitMQ, então as réplicas seguem aceitando | 202 e `QUEUED` até o broker voltar | `OutboxRelayIT`; `pico.py` aceita 10 envios (todos 202) com o RabbitMQ sem réplicas e conclui os 40 |
| **Banco fora enquanto chegam eventos de status** | Cada consumidor repete 5 vezes (1 s dobrando até 10 s) e devolve a mensagem. `video.status` e `video.process.dlq` não têm limite de entregas, então nada é descartado; a mensagem gira (aviso no log a cada cerca de 15 s) até o banco voltar | O estado atrasa e se acerta quando o banco volta | [`MessageRetryTest`](../services/video-service/src/test/kotlin/com/fiapx/video/infrastructure/messaging/MessageRetryTest.kt), `TopologyPoliciesTest` |
| **Armazenamento fora no envio** | Nada é gravado no banco | 503 `STORAGE_UNAVAILABLE` | [`VideoStorageIT`](../services/video-service/src/test/kotlin/com/fiapx/video/infrastructure/storage/VideoStorageIT.kt), `UploadVideoUseCaseTest` |
| **Armazenamento fora no worker** | 2 tentativas locais (2 s e 4 s); persistindo, a mensagem volta à fila e conta entrega | Atraso; esgotadas as 3 entregas, `FAILED` | `WorkerFlowIT` (3 entregas, DLQ com `delivery_limit`) |
| **Armazenamento fora no meio de um download** | O serviço registra ERROR com o id do vídeo e fecha a conexão (`Connection: close`), sem escrever JSON em uma resposta já iniciada | Download interrompido (arquivo truncado) | [`VideoDownloadTest`](../services/video-service/src/test/kotlin/com/fiapx/video/presentation/VideoDownloadTest.kt) |
| **Servidor de e-mail fora por pouco tempo** | 4 tentativas por entrega (esperas de 2 s, 10 s e 30 s) e 3 entregas: tolera cerca de 2 minutos fora | O e-mail chega depois | Medido com o Mailpit parado 38 s: o e-mail chegou sozinho. [`MessageRetryTest`](../services/notification-service/src/test/kotlin/com/fiapx/notification/infrastructure/messaging/MessageRetryTest.kt) |
| **Servidor de e-mail fora por muito tempo** | A mensagem vai para `video.notification.dlq` (motivo `delivery_limit`) e **não é reenviada sozinha** | O vídeo está `FAILED`, mas o e-mail não sai. Procedimento manual na seção 13 | Medido: com o servidor fora, a mensagem foi para a fila morta aos 133 s |
| **Pico de envios acima da capacidade** | O filtro de admissão olha o `Content-Length`: 411 sem ele, 413 acima de 200 MB e 503 `UPLOAD_CAPACITY_EXCEEDED` com `Retry-After` quando a soma dos envios em andamento passa de 800 MB por réplica (cabe no `/tmp` de 1 Gi). Recusar antes de aceitar é contrapressão, não perda | A tela espera e repete até 5 vezes | [`UploadAdmissionHttpTest`](../services/video-service/src/test/kotlin/com/fiapx/video/presentation/UploadAdmissionHttpTest.kt); `pico.py`: 0 repetições por 503 com 10 envios simultâneos |
| **Evento repetido ou fora de ordem** | A transição é um `UPDATE` condicional ao estado de origem: o repetido é ignorado | Nada muda | `VideoStatusTransitionTest`, `VideoTransitionsIT` (teste de concorrência com 200 rodadas) |
| **Duas réplicas tratando o mesmo vídeo** | Worker: a chave do zip é fixa (`outputs/{id}/frames.zip`), reprocessar sobrescreve. Estado: `UPDATE` condicional. E-mail: chave única `(video_id, type)`. Outbox: `FOR UPDATE SKIP LOCKED` impede dois relés na mesma linha | Um zip, um estado final, um e-mail | `NotificationFlowIT`, `OutboxRelayIT` |
| **Usuário pedindo o vídeo de outro** | Consulta e download devolvem 404 (corpo idêntico ao de um id inexistente); a lista traz só os próprios | 404 | Passos 7 e 8 do `fluxo_completo.py`; [`VideoControllerTest`](../services/video-service/src/test/kotlin/com/fiapx/video/presentation/VideoControllerTest.kt) |
| **Serviço de trás fora da borda** | A borda segue pronta e devolve o erro em JSON (`{code, message}`), sem a página padrão do nginx | 502/503/504 com `SERVICE_UNAVAILABLE` | Medido com `auth-service` em 0 réplicas: login devolveu 502 em JSON |

## 8. Escala e teste de pico

O `ScaledObject` do KEDA ([`scaledobject.yaml`](../infra/k8s/scaling/scaledobject.yaml)) escala o `processing-worker` de 1 a 4
pods pelo tamanho de `video.process`, contando mensagens prontas **mais** as não confirmadas (contar só as prontas zeraria a
fila enquanto os workers ainda trabalham e a redução cortaria o serviço no meio), com alvo de 2 por réplica e consulta a cada 5 s.
A volta para 1 réplica espera uma janela de estabilização de 60 s (com mínimo 1, quem decide é o HPA e não o `cooldownPeriod`).
O Deployment do worker não declara `replicas`, para que um `kubectl apply` não derrube a escala no meio de um pico.

O teste de pico é [`e2e/pico.py`](../e2e/pico.py): gera uma amostra pesada em CPU e leve em disco (1920x1080, 480 quadros por
segundo, 60 s, cerca de 1,1 MiB; precisa de `ffmpeg` e `kubectl` na máquina) e segue quatro etapas: (a) 30 envios, 10 em
paralelo, todos 202; (b) com a fila ainda cheia e mais de uma réplica no ar, apaga um pod do worker (encerramento normal);
(c) escala o RabbitMQ a zero réplicas, faz 10 envios (todos 202), espera 20 s e o devolve; (d) espera os 40 chegarem a
`COMPLETED`. Confere também que o pico de réplicas passa de 1, que o worker volta a 1 réplica, que as filas mortas ficam vazias e que
nenhum e-mail de falha sai. Resultado das quatro execuções seguidas, todas `OK: 40/40, pico de 4 réplicas`:

| Rodada | Fim dos 40 vídeos (desde o início) | Worker de volta a 1 réplica (desde o início) |
|---|---|---|
| 1 | 243 s | 264 s |
| 2 | 213 s | 264 s |
| 3 | 202 s | 265 s |
| 4 | 222 s | 279 s |

Com 1 worker sozinho, a vazão medida foi de cerca de 8,8 s por vídeo (30 vídeos em cerca de 265 s). No pico, o nó ficou com 29%
da memória pedida e 73% dos limites, sem pod `Pending` nem `OOMKilled`. Ressalvas: o cluster roda Kubernetes 1.37 e o KEDA
2.21.1 declara suporte a 1.34 a 1.36 (funcionou nas quatro rodadas); uma amostra 4K estourou a memória de 768 Mi do worker e
foi descartada; o painel `fiapx-processamento` do Grafana mostra as réplicas, as filas e o tempo de processamento durante o pico.

## 9. Segurança

| Tema | Como é |
|---|---|
| Senha | BCrypt com custo 10; 8 a 72 caracteres (e até 72 bytes, limite do BCrypt) ([`UserInputRules`](../services/auth-service/src/main/kotlin/com/fiapx/auth/domain/UserInputRules.kt)) |
| Token | JWT RS256, emissor `fiapx-auth`, validade de 3600 s, com `sub` (UUID), `email` e `exp` obrigatórios. Os outros serviços validam pela chave pública do JWKS, sem segredo compartilhado ([`JwtClaimsValidator`](../services/video-service/src/main/kotlin/com/fiapx/video/infrastructure/security/JwtClaimsValidator.kt)) |
| Isolamento | Toda consulta de vídeo filtra pelo dono; vídeo alheio é 404 |
| Segredos | Gerados por [`secrets.sh`](../infra/local/secrets.sh) em `infra/local/.env` (fora do git) e entregues como Secrets do Kubernetes; nenhuma senha em arquivo versionado |
| Banco | Um usuário por banco, que só entra no seu ([`init-databases.sql`](../infra/k8s/base/postgres/init-databases.sql)) |
| Borda | Cabeçalhos `nosniff`, `X-Frame-Options: DENY`, `Referrer-Policy: no-referrer`, CSP restrita à própria origem; caminhos com `;` ou `..` não chegam ao Actuator; erros em JSON |
| Contêineres | Sem root, raiz somente leitura, `capabilities` removidas, sem token de conta de serviço; imagens de infraestrutura fixadas por digest ([`IMAGENS.md`](../infra/k8s/base/IMAGENS.md)) |
| Cadeia de build | `gradle/verification-metadata.xml` guarda o SHA-256 de tudo o que o Gradle baixa; ações do GitHub fixadas por SHA |

## 10. Observabilidade

O Prometheus coleta a cada 5 s os pods do namespace com a anotação `prometheus.io/scrape` (`/actuator/prometheus`, só dentro do
cluster) e a família de métricas por fila do RabbitMQ; a retenção é de 6 h. O Grafana provisiona a fonte de dados e o painel
[`dashboard-fiapx.json`](../infra/k8s/observability/dashboard-fiapx.json) (13 painéis: filas, mensagens mortas, réplicas do
worker, outbox pendente, vídeos por minuto, tempo de processamento p50 e p95, e-mails por resultado e respostas HTTP). Métricas de
negócio: `fiapx_videos_uploaded_total`, `fiapx_videos_processed_total{result}`, `fiapx_video_processing_seconds`,
`fiapx_outbox_pending` e `fiapx_notifications_sent_total{result}`; nenhum rótulo carrega id, e-mail ou nome de arquivo. Os logs
saem em JSON só no cluster. Detalhes em [`infra/local/README.md`](../infra/local/README.md#monitoramento-prometheus-e-grafana) e no [ADR 0006](adr/0006-observabilidade.md).

## 11. Como subir e testar

Resumo (o passo a passo está no [README](../README.md)):

```bash
infra/local/up.sh               # cluster kind, plataforma e KEDA
scripts/deploy-kind.sh all      # imagens, manifestos e smoke dos cinco componentes
python3 e2e/fluxo_completo.py   # termina com OK (9/9)
```

## 12. Como seria em nuvem

Esta seção é discussão: nada abaixo foi implantado. Como os serviços falam protocolos abertos (JDBC, AMQP, S3, SMTP), a troca
é de endpoints e credenciais, quase sem mudança de código; o que muda é a operação.

| Local | Equivalente gerenciado | O que muda |
|---|---|---|
| PostgreSQL em StatefulSet | Banco relacional gerenciado | Backup, alta disponibilidade e atualização deixam de ser nossos; o `init-databases.sql` vira provisionamento de usuários e bancos |
| RabbitMQ em StatefulSet | RabbitMQ gerenciado | A `definitions.json` e a policy continuam valendo; o cluster do broker passa a ter vários nós |
| SeaweedFS | Armazenamento de objetos S3 | Troca de endpoint e credencial; passa a fazer sentido uma política de retenção (ver seção 13) |
| Mailpit | Serviço de envio de e-mail | `SPRING_MAIL_*` e um Secret (ver seção 13) |
| kind e KEDA | Kubernetes gerenciado e KEDA | Escala de nós, além da de pods, para sustentar mais de 4 workers |
| Borda nginx | Balanceador e TLS gerenciados | TLS e limitação de taxa passam a existir |
| Prometheus e Grafana | Monitoramento gerenciado ou os mesmos em cluster | Retenção maior |

## 13. Limites conhecidos

- **Sem retenção:** vídeos e zips não são apagados. O armazenamento local tem 5 Gi; `pico.py` grava cerca de 65 MB por execução.
  Em produção seria preciso uma política de expiração.
- **Download sem `Range`:** uma requisição com `Range` recebe o arquivo inteiro (200). O download também fecha a conexão
  (`Connection: close`).
- **Sem TLS nem limitação de taxa** na borda: é um ambiente local.
- **Envio sem `Content-Length`:** o serviço exige o cabeçalho (411), mas um envio em `Transfer-Encoding: chunked` passando pela
  borda foi aceito (202) na medição; clientes devem mandar `Content-Length`, como fazem a tela, o `fluxo_completo.py` e o Postman.
- **Entrega "pelo menos uma vez":** o outbox pode publicar o mesmo evento duas vezes (queda entre a confirmação e a marcação) e
  os consumidores toleram isso. Pode haver **e-mail duplicado** em dois casos estreitos: a queda do processo entre o envio do
  e-mail e a confirmação da transação, e a entrega duplicada concorrente que espera a trava de uma primeira cuja confirmação
  falha depois do envio. Se nem a gravação posterior do registro funcionar, o serviço registra `notification.sent-unrecorded` e
  confirma a mensagem, para não reenviar com certeza.
- **`video.notification.dlq` não é reprocessada sozinha.** Procedimento manual, pela API de management do RabbitMQ, com o
  RabbitMQ acessível em `localhost:30091` (a senha vem do Secret `rabbitmq-credentials`, sem ser impressa):

  ```bash
  RMQ_PW="$(kubectl --context kind-fiapx -n fiapx get secret rabbitmq-credentials -o jsonpath='{.data.RABBITMQ_PASSWORD}' | openssl base64 -d -A)"
  A=http://localhost:30091/api
  r() { curl -s -u "fiapx:$RMQ_PW" -H 'content-type: application/json' "$@"; }
  # lê uma mensagem da fila morta e a remove (ack_requeue_false); repita até voltar []
  r -X POST "$A/queues/%2F/video.notification.dlq/get" -d '{"count":1,"ackmode":"ack_requeue_false","encoding":"auto"}'
  # republica o conteúdo do campo "payload" da resposta (troque o marcador abaixo por ele)
  r -X POST "$A/exchanges/%2F/fiapx.video/publish" -d '{"properties":{"delivery_mode":2},"routing_key":"video.processing.failed","payload":"<payload da mensagem>","payload_encoding":"string"}'
  ```

  A resposta da leitura traz o `payload` e, em `properties.headers["x-death"]`, o motivo (`delivery_limit` ou `rejected`) e a
  chave original (`video.processing.failed`). Antes de reprocessar, corrija a causa (o servidor de e-mail): uma mensagem
  malformada é rejeitada de novo e volta à fila morta com motivo `rejected`. O procedimento foi conferido no cluster local com
  uma mensagem malformada. A API de management mostra a contagem das filas com atraso logo depois de ler ou remover; para
  conferir na hora use `kubectl --context kind-fiapx -n fiapx exec rabbitmq-0 -c rabbitmq -- rabbitmqctl -q list_queues name messages`.
- **Servidor SMTP real:** em [`configmap.yaml`](../infra/k8s/services/notification-service/configmap.yaml) trocar `SPRING_MAIL_HOST` e
  `SPRING_MAIL_PORT` e acrescentar `SPRING_MAIL_USERNAME`, `SPRING_MAIL_PROPERTIES_MAIL_SMTP_AUTH` e
  `SPRING_MAIL_PROPERTIES_MAIL_SMTP_STARTTLS_ENABLE`; a credencial entra por um Secret na variável `SPRING_MAIL_PASSWORD`
  (como já é feito com as do banco) e o remetente é `APP_MAIL_FROM`. O e-mail do cadastro só aceita endereços ASCII.
- **Runner do deploy:** o `deploy.yml` roda em um runner self-hosted com o rótulo `fiapx-kind`; o `runner.sh` não suporta Windows,
  então neste ambiente o runner não foi registrado e o deploy automático não foi exercitado. O deploy manual
  (`scripts/deploy-kind.sh all`) foi.
- **Em produção mudariam:** réplicas e alta disponibilidade dos três bancos e do broker, TLS, retenção de objetos, limitação de
  taxa, reprocessamento automático da fila morta de notificações e um servidor SMTP real.
