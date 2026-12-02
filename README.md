# FIAP X — Processamento de vídeos

[![CI](https://github.com/DevEgF/fiapx-video-processing/actions/workflows/ci.yml/badge.svg?branch=develop)](https://github.com/DevEgF/fiapx-video-processing/actions/workflows/ci.yml)
[![Quality Gate](https://sonarcloud.io/api/project_badges/measure?project=DevEgF_fiapx-video-processing&metric=alert_status)](https://sonarcloud.io/project/overview?id=DevEgF_fiapx-video-processing)
[![Cobertura](https://sonarcloud.io/api/project_badges/measure?project=DevEgF_fiapx-video-processing&metric=coverage)](https://sonarcloud.io/project/overview?id=DevEgF_fiapx-video-processing)

Hackathon da pós-graduação em Arquitetura de Software (SOAT). O sistema recebe vídeos, extrai um quadro por segundo e devolve as
imagens em um arquivo `.zip`. Tem login, fila de processamento que escala sozinha, acompanhamento do estado de cada vídeo e aviso
de erro por e-mail. Roda inteiro em um cluster Kubernetes local (kind).

```mermaid
flowchart LR
  U["Usuário"] --> E["edge (nginx + tela)"]
  E -->|"/api/auth"| A["auth-service"]
  E -->|"/api/videos"| V["video-service"]
  V -->|"video.uploaded"| Q{{"RabbitMQ"}}
  Q --> W["processing-worker (1 a 4, KEDA)"]
  W -->|"video.processing.*"| Q
  Q --> V
  Q -->|"falhas"| N["notification-service"]
  N -->|"SMTP"| M["Mailpit"]
  V & W --> S[("S3")]
  A & V & N --> P[("PostgreSQL")]
```

## Documentação

| Documento | Conteúdo |
|---|---|
| [`docs/arquitetura.md`](docs/arquitetura.md) | Requisitos e onde cada um é atendido, diagramas, estados, mensageria, o que acontece em cada falha, escala e teste de pico, limites conhecidos |
| [`docs/banco-de-dados.md`](docs/banco-de-dados.md) | Modelo de cada banco e onde estão os scripts que criam o banco e os demais recursos |
| [`docs/adr/`](docs/adr) | Seis decisões de arquitetura: [monorepo](docs/adr/0001-monorepo.md), [mensageria e outbox](docs/adr/0002-mensageria-e-outbox.md), [armazenamento](docs/adr/0003-armazenamento.md), [autenticação](docs/adr/0004-autenticacao.md), [escala](docs/adr/0005-escala.md), [observabilidade](docs/adr/0006-observabilidade.md) |
| [`infra/local/README.md`](infra/local/README.md) | Plataforma local: comandos, portas, segredos, mensageria, armazenamento, monitoramento e runner |
| [`postman/`](postman) | Coleção e ambiente do Postman, com o mesmo roteiro do teste de ponta a ponta |

## Estrutura

Um repositório Gradle com quatro serviços Kotlin/Spring Boot, que não compartilham código:

| Serviço | Projeto Gradle | Pacote | Responsabilidade |
| --- | --- | --- | --- |
| Autenticação | `:services:auth-service` | `com.fiapx.auth` | Cadastro, login e chave pública do JWT |
| Vídeos | `:services:video-service` | `com.fiapx.video` | Envio, listagem, download, estado e outbox |
| Processamento | `:services:processing-worker` | `com.fiapx.worker` | Extração dos quadros com o ffmpeg e geração do zip |
| Notificação | `:services:notification-service` | `com.fiapx.notification` | E-mail de falha, um por vídeo |

Além deles: [`edge/`](edge) (nginx e tela), [`contracts/events/`](contracts/events) (exemplos canônicos dos eventos),
[`infra/`](infra) (kind, manifestos, KEDA, Prometheus e Grafana), [`scripts/`](scripts) (deploy), [`e2e/`](e2e) (testes de ponta
a ponta) e [`postman/`](postman). As versões ficam em `gradle/libs.versions.toml`. Cada serviço responde `GET /actuator/health`
na porta 8080, só dentro do cluster.

## Pré-requisitos

Versões com que o projeto foi executado: Docker 29 (com pelo menos 8 GiB de memória), kind 0.32, kubectl 1.36, Python 3.14,
`curl` e `openssl`. O `ffmpeg` (testado com 8.1) só é necessário para o teste de pico e para rodar os testes do
`processing-worker` fora do CI. Para compilar e testar os serviços, JDK 17. Node é opcional (só para o Postman pela linha de comando).

**No Windows, rode os scripts no Git Bash.** Os scripts são bash e chamam `kubectl.exe`; o Git Bash converte argumentos que começam
com `/` em caminhos do Windows, e os scripts já protegem os caminhos de contêiner.

## Subir em três comandos

```bash
infra/local/up.sh               # cluster kind, PostgreSQL, RabbitMQ, S3, Mailpit, Prometheus, Grafana e KEDA
scripts/deploy-kind.sh all      # build das imagens, carga no kind, apply, espera e smoke (tag = SHA curto do commit)
python3 e2e/fluxo_completo.py   # cadastro, envio, processamento, download e e-mail de erro: termina com OK (9/9)
```

`up.sh` é idempotente e pode ser repetido. `scripts/deploy-kind.sh` aceita também `build`, `load`, `apply`, `wait`, `smoke`,
`rollback` e `diagnose`. Para recriar tudo do zero: `infra/local/down.sh && infra/local/up.sh && scripts/deploy-kind.sh all`.

## Endereços

| Endereço | O que é |
|---|---|
| <http://localhost:30090> | Tela (`/`) e API (`/api`) |
| <http://localhost:30092> | Mailpit: os e-mails de falha chegam aqui |
| <http://localhost:30091> | Painel do RabbitMQ (usuário `fiapx`; a senha está no Secret `rabbitmq-credentials`) |
| <http://localhost:30093> | Grafana, painel "FIAP X — Processamento de vídeos" (sem login, só leitura) |
| <http://localhost:30094> | Prometheus |

A API pública, pela borda: `POST /api/auth/register`, `POST /api/auth/login`, `POST /api/videos`, `GET /api/videos`,
`GET /api/videos/{id}` e `GET /api/videos/{id}/download`. Os erros saem sempre como `{code, message}`.

## Como testar

```bash
./gradlew check                                   # testes de todos os serviços e gate de 80% de linhas por serviço
python3 e2e/fluxo_completo.py                     # fluxo completo pela borda: termina com OK (9/9)
python3 e2e/pico.py                               # 40 vídeos: termina com "OK: 40/40, pico de N réplicas"
npx --yes newman@6 run postman/fiapx.postman_collection.json -e postman/kind.postman_environment.json --working-dir .
```

- `./gradlew check` precisa do `ffmpeg` no PATH para os testes de extração do `processing-worker`; no Windows esses testes
  dependem de recursos de processo do Unix e falham, então a verificação oficial é o CI, em Linux.
- O teste de pico escala o worker pelo KEDA, para o RabbitMQ no meio do serviço e leva cerca de 5 minutos (medido: 4 min 20 s, com a amostra gerada na hora). Cada execução grava
  cerca de 65 MB no armazenamento do cluster (5 Gi, sem limpeza): dá para rodar dezenas de vezes antes de recriar a plataforma.
- A coleção do Postman gera os usuários e as senhas a cada execução; rode-a inteira, na ordem, a partir da raiz do repositório
  (o envio lê `e2e/amostras/amostra-3s.mp4`). No aplicativo, aponte o diretório de trabalho para a raiz do repositório.
- `infra/local/verify.sh` confere a plataforma (`OK (7/7)`), mas **esvazia as filas**: rode-o só com a plataforma ociosa.

## CI e CD

O CI ([`.github/workflows/ci.yml`](.github/workflows/ci.yml)) tem os checks `ci / build` (testes, cobertura e Sonar) e `ci / images`
(resume o build das cinco imagens, `imagem / <componente>`, incluindo `imagem / edge`).

O workflow `Deploy` ([`.github/workflows/deploy.yml`](.github/workflows/deploy.yml)) roda no runner `[self-hosted, fiapx-kind]`, na
máquina do dono, e usa o mesmo `scripts/deploy-kind.sh` do deploy manual. Dispara depois de um CI verde em push na `main`
(deste repositório, nunca de fork nem de pull request) ou à mão, que é como roda a partir da `develop`:

```bash
gh workflow run Deploy --ref develop
```

Passos: build, carga no kind, apply, espera do rollout, smoke (`GET /api/videos` sem token → 401), `e2e/fluxo_completo.py` e, em
falha, rollback e diagnóstico (com o resumo no job). Um deploy por vez e a tag é o SHA curto do commit. O workflow não cria o
cluster: a plataforma (`infra/local/up.sh`) precisa estar no ar. O registro do runner está em
[`infra/local/README.md`](infra/local/README.md#runner-do-deploy-github-actions).

## Desenvolvimento

`gradle/verification-metadata.xml` guarda o SHA-256 de tudo o que o Gradle baixa. Ao adicionar ou mudar
uma dependência ou plugin, regenere e confira:

```bash
./gradlew --no-daemon --refresh-dependencies --write-verification-metadata sha256 check bootJar sonarResolver
./gradlew --no-daemon --refresh-dependencies check bootJar sonarResolver
```

Revise o diff do arquivo antes de commitar.

Para construir um serviço isolado: `./gradlew :services:auth-service:bootJar` e
`docker build -f services/auth-service/Dockerfile -t fiapx-auth-service:dev .` (o contexto é a raiz do repositório).
