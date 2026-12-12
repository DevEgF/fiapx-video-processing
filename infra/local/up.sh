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

# KEDA (escala automática do processing-worker). Versão fixada aqui, num lugar só: o manifesto oficial da release é
# baixado, conferido pelo SHA-256 (o publicado na página da release) e aplicado com as imagens trocadas por digest
# (docker buildx imagetools inspect; ver infra/k8s/base/IMAGENS.md). 2.21.1 declara suporte ao Kubernetes 1.34 a 1.36
# (https://keda.sh/docs/2.21/operate/cluster/); o kind daqui roda 1.37.
KEDA_VERSION="2.21.1"
KEDA_SHA256="a84d4e6a53df3ad88f6a69e3288b6cbbd699746f9deaea8c7237cbc345061d58"
KEDA_DIGEST_OPERATOR="sha256:d09d92c0a310e3057a3c54df387b99abf2bf31352218dbe1adcb00e807886488"
KEDA_DIGEST_METRICS="sha256:747e376b3e80dc4f72bf4f7043f47cc4cdb56f34b1aed9531789f474996e1c84"
KEDA_DIGEST_WEBHOOKS="sha256:5f4b0b0f7831b9f53738be85e99449a1747a5effa970305fe602455ab0f4fcd3"

# Idempotente: se o operador já roda a imagem fixada, só confere que os três componentes estão disponíveis.
install_keda() {
  local atual dir sum
  atual="$("${KUBECTL[@]}" -n keda get deployment keda-operator -o jsonpath='{.spec.template.spec.containers[0].image}' 2>/dev/null || true)"
  if [ "$atual" != "ghcr.io/kedacore/keda@$KEDA_DIGEST_OPERATOR" ]; then
    echo "Instalando o KEDA $KEDA_VERSION..."
    dir="$(mktemp -d)"
    curl -fsSL -o "$dir/keda.yaml" "https://github.com/kedacore/keda/releases/download/v$KEDA_VERSION/keda-$KEDA_VERSION.yaml"
    sum="$(openssl dgst -sha256 -r "$dir/keda.yaml" | cut -d' ' -f1)"
    if [ "$sum" != "$KEDA_SHA256" ]; then
      rm -rf "$dir"
      echo "ERRO: o SHA-256 do manifesto do KEDA não confere (esperado $KEDA_SHA256, obtido $sum)." >&2
      exit 1
    fi
    cat > "$dir/kustomization.yaml" <<YAML
apiVersion: kustomize.config.k8s.io/v1beta1
kind: Kustomization
resources:
  - keda.yaml
images:
  - name: ghcr.io/kedacore/keda
    digest: $KEDA_DIGEST_OPERATOR
  - name: ghcr.io/kedacore/keda-metrics-apiserver
    digest: $KEDA_DIGEST_METRICS
  - name: ghcr.io/kedacore/keda-admission-webhooks
    digest: $KEDA_DIGEST_WEBHOOKS
YAML
    # Server-side: os CRDs passam do limite de anotação do apply comum.
    "${KUBECTL[@]}" apply --server-side --force-conflicts -k "$dir" >/dev/null
    rm -rf "$dir"
  fi
  echo "Esperando o KEDA..."
  local d
  for d in keda-operator keda-metrics-apiserver keda-admission; do
    "${KUBECTL[@]}" -n keda rollout status "deployment/$d" --timeout=240s
  done
}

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

install_keda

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
