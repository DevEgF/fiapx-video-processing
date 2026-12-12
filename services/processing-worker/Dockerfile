# syntax=docker/dockerfile:1
# Contexto de build: raiz do repositório (docker build -f services/processing-worker/Dockerfile .).
# O CI roda `./gradlew check` antes deste empacotamento.

# ---------- Build (roda na arquitetura do host; o jar é independente de arquitetura) ----------
FROM --platform=$BUILDPLATFORM gradle:9.4.0-jdk17 AS build
WORKDIR /workspace
COPY . .
RUN --mount=type=cache,target=/home/gradle/.gradle,uid=1000,gid=1000 \
    chmod +x gradlew && ./gradlew --no-daemon :services:processing-worker:bootJar \
    && find services/processing-worker/build/libs -maxdepth 1 -name '*.jar' ! -name '*-plain.jar' -exec cp {} /workspace/app.jar \; \
    && test -s /workspace/app.jar

# ---------- Runtime (índice multi-arquitetura: amd64 no CI, arm64 na máquina e no kind) ----------
FROM eclipse-temurin:17.0.20_8-jre-noble@sha256:76bf6d763e84e4d286d5ee3df61e4adeca214977f83c7d8d2327b93db582dd9d
# O ffmpeg é o que extrai os quadros: instalado sem pacotes recomendados e com o cache do apt removido.
RUN apt-get update \
    && apt-get install -y --no-install-recommends ffmpeg \
    && rm -rf /var/lib/apt/lists/* \
    && groupadd --gid 1001 app && useradd --uid 1001 --gid 1001 --no-create-home app
WORKDIR /app
COPY --from=build --chown=1001:1001 /workspace/app.jar /app/app.jar
USER 1001:1001
ENV JAVA_OPTS="-XX:MaxRAMPercentage=70.0 -XX:+UseContainerSupport"
EXPOSE 8080
# Sem argumentos sobe a aplicação; com argumentos executa o comando dado (docker run --rm <imagem> ffmpeg -version).
ENTRYPOINT ["sh", "-c", "if [ $# -gt 0 ]; then exec \"$@\"; fi; exec java $JAVA_OPTS -jar /app/app.jar", "--"]
