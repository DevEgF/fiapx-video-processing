# syntax=docker/dockerfile:1
# Borda: nginx (sem root, porta 8080) com a tela e o roteamento de /api.
# Contexto de build: raiz do repositório (docker build -f edge/Dockerfile -t fiapx-edge:<tag> .).

# ---------- Validação da configuração ----------
# No build os nomes auth-service e video-service não resolvem (o /etc/hosts é somente leitura), e o nginx -t falharia
# por isso. A validação roda numa cópia em que só esses dois nomes de host viram 127.0.0.1; sintaxe, includes,
# diretivas e caminhos são conferidos por inteiro. A imagem final leva o arquivo original, sem a substituição.
FROM nginxinc/nginx-unprivileged:1.29-alpine@sha256:0c79d56aee561a1d81c63f00eee5fb5fe29279560cdc55e91425133104c7fbe6 AS validar
USER root
COPY edge/nginx.conf /etc/nginx/nginx.conf
COPY edge/proxy-api.conf edge/proxy-stream.conf /etc/nginx/
RUN sed -e 's/auth-service:8080/127.0.0.1:8080/' -e 's/video-service:8080/127.0.0.1:8080/' /etc/nginx/nginx.conf > /tmp/validar.conf \
    && test "$(grep -c 'server 127.0.0.1:8080;' /tmp/validar.conf)" = 2 \
    && nginx -t -c /tmp/validar.conf

# ---------- Imagem final ----------
FROM nginxinc/nginx-unprivileged:1.29-alpine@sha256:0c79d56aee561a1d81c63f00eee5fb5fe29279560cdc55e91425133104c7fbe6
# Depende do estágio de validação: configuração inválida derruba o build.
COPY --from=validar /etc/nginx/nginx.conf /etc/nginx/nginx.conf
COPY --from=validar /etc/nginx/proxy-api.conf /etc/nginx/proxy-api.conf
COPY --from=validar /etc/nginx/proxy-stream.conf /etc/nginx/proxy-stream.conf
COPY edge/web/index.html /usr/share/nginx/html/index.html
USER 101
EXPOSE 8080
