# Banco de dados e recursos de infraestrutura

Este documento descreve o modelo de dados de cada serviço e onde estão os scripts que criam o banco e os demais recursos.
A visão geral do sistema está em [arquitetura.md](arquitetura.md).

## 1. Um banco por serviço

Há uma instância de PostgreSQL ([`statefulset.yaml`](../infra/k8s/base/postgres/statefulset.yaml), volume de 2 Gi) com três
bancos: `auth`, `video` e `notification`. Cada serviço acessa só o seu, com um usuário de mesmo nome que não entra nos outros
([`init-databases.sql`](../infra/k8s/base/postgres/init-databases.sql)). Os serviços não leem tabelas uns dos outros: o que
precisam saber dos outros chega por evento ou por token. O `processing-worker` não tem banco: o estado do vídeo é do
`video-service`, e o worker só lê e grava objetos.

O banco não é compartilhado porque o `auth-service` guarda credenciais e o `notification-service` guarda só o registro de
e-mails enviados; misturar os dados daria a cada serviço acesso a tabelas que não lhe dizem respeito e acoplaria as migrações.

## 2. Modelo de cada banco

### 2.1 Banco `auth` (auth-service)

```mermaid
erDiagram
  users {
    uuid id PK
    varchar_120 name
    varchar_254 email UK
    varchar_100 password_hash
    timestamptz created_at
  }
```

Script: [`V1__users.sql`](../services/auth-service/src/main/resources/db/migration/V1__users.sql).

| Coluna | Tipo | Restrições |
|---|---|---|
| `id` | `UUID` | chave primária |
| `name` | `VARCHAR(120)` | não nulo |
| `email` | `VARCHAR(254)` | não nulo; `UNIQUE` (`uk_users_email`); `CHECK (email = lower(email))` (`ck_users_email_lowercase`) |
| `password_hash` | `VARCHAR(100)` | não nulo; hash BCrypt, nunca a senha |
| `created_at` | `TIMESTAMPTZ` | não nulo |

O índice único de `email` é o que garante um cadastro por e-mail, mesmo com cadastros simultâneos (o serviço grava com
`INSERT ... ON CONFLICT DO NOTHING`). A restrição de minúsculas garante, no próprio banco, que a unicidade ignora a caixa.

### 2.2 Banco `video` (video-service)

```mermaid
erDiagram
  videos {
    uuid id PK
    uuid user_id
    varchar_254 user_email
    varchar_255 original_filename
    bigint size_bytes
    varchar_400 storage_key
    varchar_20 status
    varchar_400 zip_key
    int frame_count
    varchar_500 error_message
    timestamptz created_at
    timestamptz updated_at
  }
  outbox {
    uuid id PK
    varchar_100 routing_key
    jsonb payload
    timestamptz created_at
    timestamptz published_at
  }
```

Script: [`V1__videos_outbox.sql`](../services/video-service/src/main/resources/db/migration/V1__videos_outbox.sql). As duas tabelas
não têm chave estrangeira entre si: a linha do outbox é um evento, que sobrevive ao vídeo para ser publicado.

`videos`: um registro por envio aceito.

| Coluna | Tipo | Restrições e uso |
|---|---|---|
| `id` | `UUID` | chave primária; também é o identificador usado nas chaves do armazenamento |
| `user_id` | `UUID` | não nulo; dono (o `sub` do JWT) |
| `user_email` | `VARCHAR(254)` | não nulo; copiado do token para o evento de falha poder avisar o dono |
| `original_filename` | `VARCHAR(255)` | não nulo; só exibição, nunca entra na chave do objeto |
| `size_bytes` | `BIGINT` | não nulo; `CHECK (size_bytes > 0)` |
| `storage_key` | `VARCHAR(400)` | não nulo; `uploads/{id}/source.{ext}` |
| `status` | `VARCHAR(20)` | não nulo; `CHECK` em `QUEUED`, `PROCESSING`, `COMPLETED`, `FAILED` |
| `zip_key` | `VARCHAR(400)` | nulo até concluir; `outputs/{id}/frames.zip` |
| `frame_count` | `INT` | nulo até concluir |
| `error_message` | `VARCHAR(500)` | nulo, exceto em `FAILED`; o motivo é cortado em 500 caracteres antes de gravar |
| `created_at`, `updated_at` | `TIMESTAMPTZ` | não nulos |

Índice `ix_videos_user_created (user_id, created_at DESC)`: atende a listagem do usuário, só os vídeos dele, do mais novo para o
mais antigo, e é o que mantém a consulta por dono barata.

`outbox`: o evento é gravado na mesma transação do vídeo e levado ao RabbitMQ depois.

| Coluna | Tipo | Restrições e uso |
|---|---|---|
| `id` | `UUID` | chave primária; é o `eventId` da mensagem |
| `routing_key` | `VARCHAR(100)` | não nulo; `video.uploaded` ou `video.processing.failed` |
| `payload` | `JSONB` | não nulo; o corpo do evento |
| `created_at` | `TIMESTAMPTZ` | não nulo; define a ordem de publicação |
| `published_at` | `TIMESTAMPTZ` | nulo enquanto pendente |

Índice parcial `ix_outbox_pending (created_at) WHERE published_at IS NULL`: o relé só olha as linhas pendentes, então o custo
da busca não cresce com o histórico. O relé trava as linhas com `FOR UPDATE SKIP LOCKED`, para que as duas réplicas nunca
publiquem a mesma linha.

### 2.3 Banco `notification` (notification-service)

```mermaid
erDiagram
  notifications {
    uuid id PK
    uuid video_id
    varchar_30 type
    varchar_254 recipient
    varchar_10 status
    timestamptz sent_at
  }
```

Script: [`V1__notifications.sql`](../services/notification-service/src/main/resources/db/migration/V1__notifications.sql).

| Coluna | Tipo | Restrições e uso |
|---|---|---|
| `id` | `UUID` | chave primária |
| `video_id` | `UUID` | não nulo |
| `type` | `VARCHAR(30)` | não nulo; `CHECK (type IN ('PROCESSING_FAILED'))` |
| `recipient` | `VARCHAR(254)` | não nulo |
| `status` | `VARCHAR(10)` | não nulo; `CHECK (status = 'SENT')`: só existem linhas de e-mails enviados |
| `sent_at` | `TIMESTAMPTZ` | não nulo |

Restrição `UNIQUE (video_id, type)` (`uk_notifications_video_type`): é a trava de "um e-mail por vídeo". A linha é inserida
na mesma transação do envio e desfeita se o envio falha; um evento repetido encontra a linha e não envia de novo.

## 3. Onde estão os scripts e quem os executa

| Recurso | Arquivo | Quem executa e quando |
|---|---|---|
| Cluster kind e portas | [`kind-config.yaml`](../infra/local/kind-config.yaml) | [`up.sh`](../infra/local/up.sh), se o cluster não existe |
| Segredos (senhas, par RSA do JWT) | [`secrets.sh`](../infra/local/secrets.sh) | `up.sh`; gera em `infra/local/.env` (fora do git) só o que falta e cria os Secrets |
| Bancos e usuários | [`init-databases.sql`](../infra/k8s/base/postgres/init-databases.sql) | A imagem do PostgreSQL, **só na primeira subida do volume**; lê as senhas das variáveis do pod com `\getenv` |
| Tabelas de cada serviço | `services/*/src/main/resources/db/migration/V1__*.sql` (Flyway) | Cada serviço, ao subir, com o próprio usuário; repete a conexão até 20 vezes se o banco ainda não responde |
| Topologia do RabbitMQ (exchanges, filas, bindings, policy) | [`definitions.json`](../infra/k8s/base/rabbitmq/definitions.json) | `up.sh`, com `rabbitmqctl import_definitions` (aditivo e repetível) |
| Bucket `fiapx-videos` | [`bucket-job.yaml`](../infra/k8s/base/storage/bucket-job.yaml) | Um `Job` aplicado pelo `up.sh`; cria o bucket e aceita que já exista |
| Manifestos da plataforma | [`infra/k8s/base/`](../infra/k8s/base) | `up.sh` (`kubectl apply -k`) |
| Manifestos da aplicação e da escala | [`infra/k8s/services/`](../infra/k8s/services), [`infra/k8s/scaling/`](../infra/k8s/scaling) | [`scripts/deploy-kind.sh`](../scripts/deploy-kind.sh) |
| Prometheus e Grafana | [`infra/k8s/observability/`](../infra/k8s/observability) | `up.sh` |
| KEDA | versão e digests no começo do `up.sh` | `up.sh`, a partir do manifesto oficial conferido por SHA-256 |

Armazenamento de objetos (SeaweedFS, API S3 em `storage:8333`, volume de 5 Gi): não tem esquema; o que existe é a convenção de
chaves do bucket `fiapx-videos`, `uploads/{videoId}/source.{ext}` para o vídeo enviado e `outputs/{videoId}/frames.zip` para o
resultado. O nome original do arquivo nunca entra na chave. O RabbitMQ também tem volume (1 Gi), então as filas duráveis
sobrevivem ao reinício do pod.

### Recriar tudo do zero

```bash
infra/local/down.sh && infra/local/up.sh && scripts/deploy-kind.sh all
```

O `down.sh` apaga o cluster e os volumes (bancos, filas e objetos); o `infra/local/.env` é mantido, então as senhas e o par
RSA são reaproveitados. Para trocá-los, apague o `.env` antes do `up.sh`. Como o `init-databases.sql` só roda na primeira subida
do volume, mudar os bancos ou os usuários em um cluster que já existe exige recriar o cluster (ou o volume do PostgreSQL).
Mudar argumentos de uma fila existente também (ver [`infra/local/README.md`](../infra/local/README.md#comandos)).
