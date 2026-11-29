# Plataforma local (kind)

Cluster kind `fiapx` (contexto `kind-fiapx`, namespace `fiapx`) com PostgreSQL, RabbitMQ,
armazenamento S3 (SeaweedFS) e Mailpit, todos com volume persistente, exceto o Mailpit.
Os serviços da aplicação entram depois, por cima desta plataforma.

## Pré-requisitos

Docker em execução com pelo menos 8 GiB de memória (`docker info --format '{{.MemTotal}}'`),
`kind`, `kubectl`, `curl`, `openssl` e `python3`. Scripts em bash, compatíveis com o 3.2 do macOS.

## Comandos

```bash
infra/local/up.sh       # cluster, namespace, Secrets, manifestos, rollouts, topologia do RabbitMQ
infra/local/verify.sh   # seis conferências; imprime "OK (6/6)"
infra/local/down.sh     # apaga o cluster (e os volumes); o .env é mantido
infra/local/secrets.sh  # só gera valores que faltam no .env e recria/atualiza os Secrets
```

`up.sh` é idempotente. Os comandos `kubectl` dos scripts usam `--context kind-fiapx`.
`verify.sh` pode rodar várias vezes: limpa o que cria e deixa as filas vazias. A conferência 6
apaga os pods do PostgreSQL e do RabbitMQ de propósito.

## Portas

No host, só em 127.0.0.1:

| Porta | Uso |
|---|---|
| 30090 | borda (tela e API); reservada |
| 30091 | painel e API de management do RabbitMQ (usuário `fiapx`) |
| 30092 | Mailpit (interface e API) |
| 30093 | Grafana; reservada |
| 30094 | Prometheus; reservada |

Dentro do cluster: `postgres:5432`, `rabbitmq:5672` (métricas em `15692`), `storage:8333`
(API S3, acesso por caminho, região `us-east-1`) e `mailpit:1025` (SMTP, sem autenticação).

## Segredos

`secrets.sh` gera senhas aleatórias e o par RSA em `infra/local/.env` (ignorado pelo git;
`.env.example` lista os nomes) e cria os Secrets. Rodar de novo não troca valores já gerados.
Nenhuma senha está escrita em arquivo versionado.

| Secret | Chaves | Quem consome |
|---|---|---|
| `postgres-credentials` | `POSTGRES_PASSWORD`, `AUTH_DB_PASSWORD`, `VIDEO_DB_PASSWORD`, `NOTIFICATION_DB_PASSWORD` | PostgreSQL (cria os bancos); `auth-service`, `video-service` e `notification-service` (cada um a senha do seu banco) |
| `rabbitmq-credentials` | `RABBITMQ_PASSWORD` (usuário `fiapx`) | RabbitMQ; `video-service`, `processing-worker` e `notification-service` |
| `storage-credentials` | `STORAGE_ACCESS_KEY`, `STORAGE_SECRET_KEY` | servidor S3 e job do bucket; `video-service` e `processing-worker` |
| `jwt-keys` | `private.pem` (PKCS#8), `public.pem`; RSA 2048 | `auth-service` (assina); chave pública também em `/.well-known/jwks.json` |

Bancos `auth`, `video` e `notification`; o usuário de cada banco tem o mesmo nome e só entra nele.
O `init-databases.sql` lê as senhas das variáveis de ambiente do pod (`\getenv`) e só roda na
primeira subida do volume.

## Mensageria

A topologia está em `infra/k8s/base/rabbitmq/definitions.json` (só exchanges, filas e bindings; sem
usuários) e é importada pelo `up.sh` com `rabbitmqctl import_definitions`. Os serviços não declaram filas.
Todas as filas são quorum e duráveis; o exchange `fiapx.video` é topic e `fiapx.video.dlx` é direct.

### Limite de entregas: experimento

A regra de negócio é "no máximo 3 entregas no total; na terceira devolução a mensagem vai para a
fila de mensagens mortas, sem quarta entrega". Em RabbitMQ 4.2.9, filas quorum, `x-delivery-limit`
conta as devoluções à fila: com limite N a mensagem é entregue N+1 vezes. Experimento (API de
management: publicar e fazer `get` com `ack_requeue_true`, ou seja, devolver a mensagem, até a fila
ficar vazia), com uma fila quorum por limite e `x-dead-letter-routing-key` para uma DLQ:

```
x-delivery-limit=1 -> entregas na fila: 2; na DLQ: 1
x-delivery-limit=2 -> entregas na fila: 3; na DLQ: 1
x-delivery-limit=3 -> entregas na fila: 4; na DLQ: 1
```

Valor escolhido: **`x-delivery-limit: 2`** em `video.process` e `video.notification`. A conferência 3
do `verify.sh` repete isso: três entregas, mensagem em `video.process.dlq`, sem quarta entrega.

## Armazenamento S3 (SeaweedFS)

`chrislusf/seaweedfs:4.55`, um pod em modo `server -s3` (master, volume, filer e S3 juntos). A
credencial vem do Secret `storage-credentials` pelas variáveis `AWS_ACCESS_KEY_ID` e
`AWS_SECRET_ACCESS_KEY` do pod (administrador); requisição sem credencial recebe 403. O bucket
`fiapx-videos` é criado por um job com a própria imagem. As imagens estão em
`infra/k8s/base/IMAGENS.md`.

Para usar a topologia em testes: `infra/k8s/base/rabbitmq/definitions.json` é o arquivo a carregar
(`rabbitmqctl import_definitions` ou `POST /api/definitions` na API de management).
