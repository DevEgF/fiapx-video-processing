#!/usr/bin/env bash
# Sobe a plataforma local: cluster kind "fiapx", namespace, Secrets, PostgreSQL, RabbitMQ,
# armazenamento S3 e Mailpit. Idempotente: pode ser executado quantas vezes quiser.
# Ordem: cluster -> namespace -> Secrets -> apply -k -> espera dos rollouts -> definições do RabbitMQ.
set -euo pipefail

CLUSTER="fiapx"
CONTEXT="kind-fiapx"
NAMESPACE="fiapx"
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
BASE_DIR="$SCRIPT_DIR/../k8s/base"
OBSERVABILITY_DIR="$SCRIPT_DIR/../k8s/observability"

for tool in docker kind kubectl curl openssl; do
  if ! command -v "$tool" >/dev/null 2>&1; then
    echo "ERRO: '$tool' não encontrado no PATH." >&2
    exit 1
  fi
done
if ! docker info >/dev/null 2>&1; then
  echo "ERRO: o daemon do Docker não está respondendo. Inicie o Docker Desktop." >&2
  exit 1
fi

if kind get clusters 2>/dev/null | grep -qx "$CLUSTER"; then
  echo "Cluster kind '$CLUSTER' já existe."
else
  echo "Criando o cluster kind '$CLUSTER'..."
  kind create cluster --config "$SCRIPT_DIR/kind-config.yaml" --wait 120s
fi

KUBECTL=(kubectl --context "$CONTEXT")
KNS=("${KUBECTL[@]}" -n "$NAMESPACE")

"${KUBECTL[@]}" wait --for=condition=Ready node --all --timeout=120s

echo "Aplicando o namespace e os Secrets..."
"${KUBECTL[@]}" apply -f "$BASE_DIR/namespace.yaml" >/dev/null
"$SCRIPT_DIR/secrets.sh"

echo "Aplicando os manifestos (kubectl apply -k)..."
# O Job do bucket é recriado a cada execução (o spec de um Job não pode ser alterado);
# criar o bucket é idempotente.
"${KNS[@]}" delete job storage-bucket --ignore-not-found >/dev/null
"${KUBECTL[@]}" apply -k "$BASE_DIR"
# Monitoramento: Prometheus e Grafana (a descoberta de pods só enxerga o namespace fiapx).
"${KUBECTL[@]}" apply -k "$OBSERVABILITY_DIR"

echo "Esperando os rollouts..."
"${KNS[@]}" rollout status statefulset/postgres --timeout=240s
"${KNS[@]}" rollout status statefulset/rabbitmq --timeout=300s
"${KNS[@]}" rollout status statefulset/storage --timeout=240s
"${KNS[@]}" rollout status deployment/mailpit --timeout=180s
"${KNS[@]}" rollout status deployment/prometheus --timeout=180s
"${KNS[@]}" rollout status deployment/grafana --timeout=180s
"${KNS[@]}" wait --for=condition=complete job/storage-bucket --timeout=240s

echo "Importando a topologia do RabbitMQ (exchanges, filas, bindings e policies)..."
"${KNS[@]}" exec rabbitmq-0 -c rabbitmq -- sh -c 'rabbitmqctl import_definitions /definitions/definitions.json'

# A importação é assíncrona e aditiva (também aplica as policies num cluster que já existe): espera as cinco filas aparecerem.
i=0
until [ "$("${KNS[@]}" exec rabbitmq-0 -c rabbitmq -- rabbitmqctl -q list_queues name 2>/dev/null | grep -c '^video\.')" = "5" ]; do
  i=$((i + 1))
  if [ "$i" -ge 30 ]; then
    echo "ERRO: as filas não apareceram depois da importação das definições." >&2
    exit 1
  fi
  sleep 2
done

cat <<MSG

Plataforma local no ar (contexto $CONTEXT, namespace $NAMESPACE).
  Painel do RabbitMQ : http://localhost:30091  (usuário fiapx; senha em infra/local/.env)
  Mailpit            : http://localhost:30092
  Borda              : http://localhost:30090  (quando for implantada)
  Grafana            : http://localhost:30093  (painel sem login; administrador admin, senha em infra/local/.env)
  Prometheus         : http://localhost:30094
  No cluster         : postgres:5432 · rabbitmq:5672 · storage:8333 (bucket fiapx-videos) · mailpit:1025
Verificação: infra/local/verify.sh
MSG
