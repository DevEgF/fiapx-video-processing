# FIAP X — Processamento de vídeos

Hackathon da pós-graduação em Arquitetura de Software (SOAT). O sistema recebe vídeos, extrai um frame por segundo e devolve as imagens em um arquivo `.zip`, com fila, autenticação, acompanhamento de status e aviso de erro por e-mail.

A documentação completa entra junto com a implementação.

## Estrutura

Um repositório Gradle com quatro serviços Kotlin/Spring Boot, que não compartilham código:

| Serviço | Projeto Gradle | Pacote |
| --- | --- | --- |
| Autenticação | `:services:auth-service` | `com.fiapx.auth` |
| Vídeos | `:services:video-service` | `com.fiapx.video` |
| Processamento | `:services:processing-worker` | `com.fiapx.worker` |
| Notificação | `:services:notification-service` | `com.fiapx.notification` |

As versões ficam em `gradle/libs.versions.toml`. Cada serviço responde `GET /actuator/health` na porta 8080.

## Como construir e testar

Requer JDK 17 (o ffmpeg só será necessário quando o processamento existir).

```bash
./gradlew check                                   # testes e gate de 80% de linhas por serviço
./gradlew :services:auth-service:bootJar          # jar de um serviço
docker build -f services/auth-service/Dockerfile -t fiapx-auth-service:dev .   # contexto na raiz
```

O CI (`.github/workflows/ci.yml`) tem os checks `ci / build` (testes, cobertura e Sonar) e `ci / images`
(resume o build das quatro imagens, `imagem / <serviço>`).

## Entrega contínua

O workflow `Deploy` (`.github/workflows/deploy.yml`) roda no runner `[self-hosted, fiapx-kind]`, na máquina do dono,
e usa o mesmo `scripts/deploy-kind.sh` do deploy manual. Dispara depois de um CI verde em push na `main` (deste
repositório, nunca de fork nem de pull request) ou à mão, que é como roda a partir da `develop`:

```bash
gh workflow run Deploy --ref develop
```

Passos: build, carga no kind, apply, espera do rollout, smoke (`GET /api/videos` sem token → 401),
`e2e/fluxo_completo.py` e, em falha, rollback e diagnóstico (com o resumo no job). Um deploy por vez e a tag é o SHA
curto do commit. O workflow não cria o cluster: a plataforma (`infra/local/up.sh`) precisa estar no ar. O
registro do runner está em `infra/local/README.md`.

## Como rodar no kind

Requer Docker (8 GiB de memória), `kind`, `kubectl`, `curl`, `openssl` e `python3`. No Windows, rodar os scripts no Git Bash.

```bash
infra/local/up.sh               # plataforma: PostgreSQL, RabbitMQ, armazenamento S3 e Mailpit
scripts/deploy-kind.sh all      # build, load, apply, wait e smoke dos cinco componentes (tag = SHA curto)
python3 e2e/fluxo_completo.py   # cadastro, envio, processamento, download, e-mail de erro: termina com OK (9/9)
```

Prova de pico (escala automática do worker pelo KEDA, queda de um worker e do RabbitMQ no meio do serviço; precisa do
`ffmpeg` na máquina, que gera a amostra, e leva uns 5 a 10 min):

```bash
python3 e2e/pico.py             # 40 vídeos: termina com "OK: 40/40, pico de N réplicas"
```

Cada execução grava uns 65 MB no armazenamento S3 do cluster (5 Gi, sem limpeza): dá para rodar dezenas de vezes
antes de recriar a plataforma (`infra/local/down.sh` e `up.sh`).

Tela e API em <http://localhost:30090> (`/` e `/api`); e-mails de teste em <http://localhost:30092>.
`scripts/deploy-kind.sh` aceita também `build`, `load`, `apply`, `wait`, `smoke`, `rollback` e `diagnose`.

## Desenvolvimento

`gradle/verification-metadata.xml` guarda o SHA-256 de tudo o que o Gradle baixa. Ao adicionar ou mudar
uma dependência ou plugin, regenere e confira:

```bash
./gradlew --no-daemon --refresh-dependencies --write-verification-metadata sha256 check bootJar sonarResolver
./gradlew --no-daemon --refresh-dependencies check bootJar sonarResolver
```

Revise o diff do arquivo antes de commitar.
