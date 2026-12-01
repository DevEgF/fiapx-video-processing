# Plataforma local (kind)

Cluster kind `fiapx` (contexto `kind-fiapx`, namespace `fiapx`) com PostgreSQL, RabbitMQ,
armazenamento S3 (SeaweedFS), Mailpit, Prometheus e Grafana, todos com volume persistente, exceto o Mailpit, o Prometheus e o Grafana (retenção de 6 h).
Os serviços da aplicação e a borda entram depois, por cima desta plataforma: `scripts/deploy-kind.sh all`.

## Pré-requisitos

Docker em execução com pelo menos 8 GiB de memória (`docker info --format '{{.MemTotal}}'`),
`kind`, `kubectl`, `curl`, `openssl` e `python3`. Scripts em bash, compatíveis com o 3.2 do macOS.

## Comandos

```bash
infra/local/up.sh       # cluster, namespace, Secrets, manifestos, rollouts, topologia do RabbitMQ
infra/local/verify.sh   # sete conferências; imprime "OK (7/7)"
infra/local/down.sh     # apaga o cluster (e os volumes); o .env é mantido
infra/local/secrets.sh  # só gera valores que faltam no .env e recria/atualiza os Secrets
```

`up.sh` também instala o KEDA (namespace `keda`, versão e digests fixados no começo do script, manifesto conferido por
SHA-256), que escala o `processing-worker` de 1 a 4 réplicas pelo tamanho de `video.process`; o `ScaledObject` é aplicado
junto com a aplicação (`scripts/deploy-kind.sh`). A conferência 2 do `verify.sh` também exige o KEDA disponível.

`up.sh` é idempotente. Os comandos `kubectl` dos scripts usam `--context kind-fiapx`.
`verify.sh` pode rodar várias vezes: limpa o que cria e deixa as filas vazias. A conferência 7
apaga os pods do PostgreSQL e do RabbitMQ de propósito.

**Atenção:** `verify.sh` esvazia (purge) as cinco filas e remove os seus dados de teste. Rode-o
somente com a plataforma ociosa: com os serviços em execução ele destruiria mensagens em andamento.

**Mudança na topologia:** alterar os argumentos de uma fila no `definitions.json` (por exemplo o
`x-delivery-limit`) em um cluster que já existe faz a importação falhar com `PRECONDITION_FAILED`,
porque o RabbitMQ não altera argumentos de fila existente. É preciso apagar a fila
(`rabbitmqctl delete_queue <fila>`) ou recriar o cluster (`down.sh` e `up.sh`).

## Runner do deploy (GitHub Actions)

O workflow `Deploy` roda em um runner self-hosted com o rótulo `fiapx-kind`, nesta máquina. Como o repositório é
público, mantenha o runner ligado só enquanto houver deploy. Linux e macOS (no Windows, instale o runner pelo passo a
passo oficial, com o rótulo `fiapx-kind` e o bash do Git no PATH):

```bash
infra/local/runner.sh install   # baixa a versão fixada, confere o SHA-256 e registra (precisa do gh com acesso admin)
infra/local/runner.sh start     # liga, em segundo plano
infra/local/runner.sh status    # estado local e no GitHub
infra/local/runner.sh stop      # desliga
infra/local/runner.sh remove    # desliga e remove o registro
```

O runner fica em `~/actions-runner-fiapx` (variável `RUNNER_HOME`), fora do repositório. O token de registro é obtido
na hora pelo `gh` e não é gravado. O secret do Sonar (`SONAR_TOKEN`) é gravado uma vez com `gh secret set` e só é lido
pelo job `ci / build`, nunca pelo `Deploy`. O deploy exige o cluster `fiapx` no ar (`infra/local/up.sh`).

## Portas

No host, só em 127.0.0.1:

| Porta | Uso |
|---|---|
| 30090 | borda (tela em `/` e API em `/api`); implantada por `scripts/deploy-kind.sh` |
| 30091 | painel e API de management do RabbitMQ (usuário `fiapx`) |
| 30092 | Mailpit (interface e API) |
| 30093 | Grafana (painel "FIAP X — Processamento de vídeos" sem login; administrador `admin`) |
| 30094 | Prometheus (interface e API) |

Dentro do cluster: `postgres:5432`, `rabbitmq:5672` (métricas em `15692`), `storage:8333`
(API S3, acesso por caminho, região `us-east-1`), `mailpit:1025` (SMTP, sem autenticação), `prometheus:9090` e `grafana:3000`.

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
| `grafana-credentials` | `GRAFANA_ADMIN_PASSWORD` (usuário `admin`) | Grafana (o acesso anônimo é só de leitura) |

Bancos `auth`, `video` e `notification`; o usuário de cada banco tem o mesmo nome e só entra nele.
O `init-databases.sql` lê as senhas das variáveis de ambiente do pod (`\getenv`) e só roda na
primeira subida do volume.

## Mensageria

A topologia está em `infra/k8s/base/rabbitmq/definitions.json` (exchanges, filas, bindings e a policy abaixo; sem
usuários) e é importada pelo `up.sh` com `rabbitmqctl import_definitions`. Os serviços não declaram filas.
Todas as filas são quorum e duráveis; o exchange `fiapx.video` é topic e `fiapx.video.dlx` é direct.

### Policy: filas de eventos sem limite de entregas

`video.status` e `video.process.dlq` não têm `x-delivery-limit`, e o padrão do RabbitMQ 4.2 para filas quorum é 20
devoluções (21 entregas); depois disso, sem exchange de mensagens mortas, o broker **descarta** a mensagem. Essas filas
carregam o estado final de cada vídeo (`completed`, `failed`) e as mensagens mortas; perdê-las numa queda longa do banco
deixaria o vídeo preso para sempre. Por isso o `definitions.json` tem a policy `eventos-sem-limite-de-entregas`
(`^video\.(status|process\.dlq)$`, só filas quorum, `{"delivery-limit": -1}`: sem limite). É policy, e não argumento de
fila, porque mudar argumento exigiria apagar e recriar as filas; a importação do `up.sh` é aditiva e a aplica num cluster que
já existe. As outras três filas mantêm o `x-delivery-limit: 2` e a regra das 3 entregas (a policy não casa com elas).
Mensagem inválida não fica em laço: o consumidor a rejeita sem devolvê-la à fila (`AmqpRejectAndDontRequeueException`) e só
falha transitória do banco devolve a mensagem, depois de tentativas locais.
`verify.sh` confere a policy efetiva nas duas filas (e a ausência nas outras três).

### Limite de entregas: experimento

A regra de negócio é "no máximo 3 entregas no total; na terceira devolução a mensagem vai para a
fila de mensagens mortas, sem quarta entrega". Em RabbitMQ 4.2.9, filas quorum, `x-delivery-limit`
conta as devoluções à fila: com limite N a mensagem é entregue N+1 vezes. Experimento, com
uma fila quorum por limite (1, 2 e 3) e uma DLQ de apoio, tudo pela API de management
(`get` com `ackmode=ack_requeue_true` devolve a mensagem à fila). Para repetir:

```bash
# usuário fiapx; a senha vem do Secret rabbitmq-credentials
RMQ_PW="$(kubectl --context kind-fiapx -n fiapx get secret rabbitmq-credentials -o jsonpath='{.data.RABBITMQ_PASSWORD}' | openssl base64 -d -A)"
A=http://localhost:30091/api
r() { curl -s -u "fiapx:$RMQ_PW" -H 'content-type: application/json' "$@"; }

# fila de apoio que recebe as mensagens mortas
r -X PUT "$A/queues/%2F/exp.dlq" -d '{"durable":true,"arguments":{"x-queue-type":"quorum"}}'

for L in 1 2 3; do
  # declara a fila quorum com o limite L; dead-letter pelo exchange padrão, direto para exp.dlq
  r -X PUT "$A/queues/%2F/exp.l$L" -d "{\"durable\":true,\"arguments\":{\"x-queue-type\":\"quorum\",\"x-delivery-limit\":$L,\"x-dead-letter-exchange\":\"\",\"x-dead-letter-routing-key\":\"exp.dlq\"}}"
  # publica uma mensagem
  r -X POST "$A/exchanges/%2F/amq.default/publish" -d "{\"properties\":{},\"routing_key\":\"exp.l$L\",\"payload\":\"x\",\"payload_encoding\":\"string\"}" >/dev/null
  # lê e devolve até a fila esvaziar (no máximo 6 vezes), contando as entregas
  n=0
  for i in 1 2 3 4 5 6; do
    g=$(r -X POST "$A/queues/%2F/exp.l$L/get" -d '{"count":1,"ackmode":"ack_requeue_true","encoding":"auto"}')
    [ "$g" = "[]" ] && break
    n=$((n+1))
  done
  sleep 1
  # conta o que chegou na DLQ (consome a mensagem)
  d=$(r -X POST "$A/queues/%2F/exp.dlq/get" -d '{"count":1,"ackmode":"ack_requeue_false","encoding":"auto"}')
  echo "x-delivery-limit=$L -> entregas na fila: $n; na DLQ: $([ "$d" = "[]" ] && echo 0 || echo 1)"
done

# limpeza
for q in exp.l1 exp.l2 exp.l3 exp.dlq; do r -X DELETE "$A/queues/%2F/$q"; done
```

Resultado:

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

## Monitoramento (Prometheus e Grafana)

Manifestos em `infra/k8s/observability/`, aplicados pelo `up.sh`. O Prometheus (retenção de 6 h) descobre os pods do
namespace `fiapx` pela anotação `prometheus.io/scrape` (os quatro serviços, em `/actuator/prometheus`, só dentro do
cluster: a borda não repassa o Actuator) e coleta do RabbitMQ só a família de métricas por fila
(`/metrics/detailed?family=queue_coarse_metrics`, porta 15692). O acesso ao cluster é por `Role` e `RoleBinding` do
namespace, sem `ClusterRole`. O Grafana tem a fonte de dados e o painel "FIAP X — Processamento de vídeos" provisionados
por ConfigMap, abre sem login (só leitura) e atualiza a cada 5 s.

Métricas de negócio: `fiapx_videos_uploaded_total` (`video-service`), `fiapx_videos_processed_total{result}` e
`fiapx_video_processing_seconds` (`processing-worker`; `result` = `completed`, `failed` ou `retry`),
`fiapx_outbox_pending` (`video-service`) e `fiapx_notifications_sent_total{result}` (`notification-service`; `result` =
`sent`, `duplicate` ou `failed`). Nenhum rótulo carrega id de vídeo, de usuário, e-mail ou nome de arquivo.

Nos ConfigMaps dos serviços, `LOGGING_STRUCTURED_FORMAT_CONSOLE=logstash` liga os logs em JSON, só no cluster; rodando
local e nos testes o formato é o de texto de sempre.
