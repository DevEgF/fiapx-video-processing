#!/usr/bin/env bash
# Deploy dos cinco componentes (auth-service, video-service, processing-worker, notification-service e edge)
# no cluster kind local. Uma fonte só para o deploy manual e o do pipeline. Compatível com o bash 3.2 do macOS,
# com Linux e com o Git Bash do Windows. Pré-requisito: plataforma no ar (infra/local/up.sh).
#
# Uso: scripts/deploy-kind.sh <build|load|apply|wait|smoke|rollback|diagnose|all>
#
# Variáveis (todas opcionais):
#   IMAGE_TAG        tag das imagens (padrão: SHA curto do git, ou "local" fora de um commit)
#   KIND_CLUSTER     nome do cluster kind (padrão: fiapx)
#   KUBE_CONTEXT     contexto do kubectl (padrão: kind-fiapx)
#   NAMESPACE        namespace (padrão: fiapx)
#   ROLLOUT_TIMEOUT  timeout do rollout status (padrão: 300s)
#   SMOKE_ATTEMPTS   tentativas do smoke test (padrão: 30)
#   SMOKE_INTERVAL   segundos entre tentativas (padrão: 4)
#   EDGE_URL         endereço da borda (padrão: http://127.0.0.1:30090)
#   COMPONENTS       componentes a tratar (padrão: os cinco; ex.: COMPONENTS=edge para implantar só a borda)
set -euo pipefail

COMPONENTS="${COMPONENTS:-auth-service video-service processing-worker notification-service edge}"

ROOT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
KIND_CLUSTER="${KIND_CLUSTER:-fiapx}"
KUBE_CONTEXT="${KUBE_CONTEXT:-kind-fiapx}"
NAMESPACE="${NAMESPACE:-fiapx}"
ROLLOUT_TIMEOUT="${ROLLOUT_TIMEOUT:-300s}"
SMOKE_ATTEMPTS="${SMOKE_ATTEMPTS:-30}"
SMOKE_INTERVAL="${SMOKE_INTERVAL:-4}"
EDGE_URL="${EDGE_URL:-http://127.0.0.1:30090}"

if [ -z "${IMAGE_TAG:-}" ]; then
  IMAGE_TAG="$(git -C "$ROOT_DIR" rev-parse --short HEAD 2>/dev/null || echo local)"
fi

log() { printf '[deploy-kind] %s\n' "$*"; }
fail() { printf '[deploy-kind] ERRO: %s\n' "$*" >&2; exit 1; }

kube() { kubectl --context "$KUBE_CONTEXT" --namespace "$NAMESPACE" "$@"; }

image_of() { printf 'fiapx-%s:%s' "$1" "$IMAGE_TAG"; }

dockerfile_of() {
  if [ "$1" = "edge" ]; then
    printf '%s/edge/Dockerfile' "$ROOT_DIR"
  else
    printf '%s/services/%s/Dockerfile' "$ROOT_DIR" "$1"
  fi
}

validate_tag() {
  case "$IMAGE_TAG" in
    latest) fail "a tag 'latest' não é permitida; use o SHA do commit" ;;
  esac
  if ! printf '%s' "$IMAGE_TAG" | grep -Eq '^[A-Za-z0-9_][A-Za-z0-9_.-]{0,127}$'; then
    fail "IMAGE_TAG inválida: '$IMAGE_TAG'"
  fi
}

require_cluster() {
  kind get clusters 2>/dev/null | grep -qx "$KIND_CLUSTER" \
    || fail "cluster kind '$KIND_CLUSTER' não existe; suba a plataforma com infra/local/up.sh"
  kubectl config get-contexts "$KUBE_CONTEXT" >/dev/null 2>&1 \
    || fail "contexto '$KUBE_CONTEXT' não existe; suba a plataforma com infra/local/up.sh"
}

cmd_build() {
  validate_tag
  local c
  for c in $COMPONENTS; do
    log "docker build $(image_of "$c")"
    docker build -f "$(dockerfile_of "$c")" -t "$(image_of "$c")" "$ROOT_DIR"
  done
}

cmd_load() {
  validate_tag
  require_cluster
  local c
  for c in $COMPONENTS; do
    log "kind load docker-image $(image_of "$c") --name $KIND_CLUSTER"
    kind load docker-image "$(image_of "$c")" --name "$KIND_CLUSTER"
  done
}

cmd_apply() {
  validate_tag
  require_cluster
  # Overlay temporário: só fixa a tag das imagens sobre infra/k8s. Fica dentro do repositório (o .gitignore o
  # cobre) porque o kustomize não aceita base com caminho absoluto; é apagado ao final, inclusive em erro.
  local status=0 c
  OVERLAY_DIR="$(mktemp -d "$ROOT_DIR/.deploy-overlay.XXXXXX")"
  trap 'rm -rf "$OVERLAY_DIR"' EXIT INT TERM
  {
    printf 'apiVersion: kustomize.config.k8s.io/v1beta1\nkind: Kustomization\nresources:\n  - ../infra/k8s\nimages:\n'
    for c in $COMPONENTS; do
      printf '  - name: fiapx-%s\n    newTag: "%s"\n' "$c" "$IMAGE_TAG"
    done
  } > "$OVERLAY_DIR/kustomization.yaml"
  log "kubectl apply -k (tag $IMAGE_TAG)"
  kube apply -k "$OVERLAY_DIR" || status=$?
  rm -rf "$OVERLAY_DIR"
  trap - EXIT INT TERM
  return "$status"
}

cmd_wait() {
  require_cluster
  local c
  # "|| return 1" explícito: cmd_all chama esta função dentro de um if, onde o set -e não vale.
  for c in $COMPONENTS; do
    log "aguardando deployment/$c"
    kube rollout status "deployment/$c" --timeout="$ROLLOUT_TIMEOUT" || return 1
  done
}

# Uma verificação do smoke: método e caminho, código esperado e, opcionalmente, um texto no corpo.
smoke_check() {
  local caminho="$1" esperado="$2" texto="${3:-}" corpo codigo
  corpo="$(mktemp)"
  codigo="$(curl -s --max-time 5 -o "$corpo" -w '%{http_code}' "${EDGE_URL}${caminho}" 2>/dev/null || true)"
  if [ "$codigo" = "$esperado" ] && { [ -z "$texto" ] || grep -q -- "$texto" "$corpo"; }; then
    rm -f "$corpo"
    return 0
  fi
  SMOKE_ULTIMO="GET $caminho -> ${codigo:-sem resposta} (esperado $esperado${texto:+, com '$texto'})"
  rm -f "$corpo"
  return 1
}

# A escala automática do worker (ScaledObject do KEDA) tem de estar Ready=True; só vale quando o worker faz parte do deploy.
smoke_scaledobject() {
  case " $COMPONENTS " in
    *" processing-worker "*) ;;
    *) return 0 ;;
  esac
  local pronto
  pronto="$(kube get scaledobject processing-worker -o jsonpath='{.status.conditions[?(@.type=="Ready")].status}' 2>/dev/null || true)"
  if [ "$pronto" = "True" ]; then
    return 0
  fi
  SMOKE_ULTIMO="scaledobject/processing-worker Ready=${pronto:-ausente} (esperado True)"
  return 1
}

cmd_smoke() {
  local attempt=1 SMOKE_ULTIMO=""
  log "smoke test em $EDGE_URL"
  while [ "$attempt" -le "$SMOKE_ATTEMPTS" ]; do
    if smoke_check "/" 200 "FIAP X - Processador de V" \
      && smoke_check "/api/videos" 401 '"code"' \
      && smoke_check "/healthz" 200 \
      && smoke_scaledobject; then
      log "smoke ok na tentativa $attempt: tela, API (401 em JSON sem token), /healthz e escala automática (ScaledObject Ready)"
      return 0
    fi
    log "tentativa $attempt/$SMOKE_ATTEMPTS: $SMOKE_ULTIMO; nova tentativa em ${SMOKE_INTERVAL}s"
    attempt=$((attempt + 1))
    sleep "$SMOKE_INTERVAL"
  done
  printf '[deploy-kind] ERRO: smoke test falhou em %s tentativas (última: %s)\n' "$SMOKE_ATTEMPTS" "$SMOKE_ULTIMO" >&2
  return 1
}

cmd_rollback() {
  require_cluster
  local c revisions
  for c in $COMPONENTS; do
    if ! kube get "deployment/$c" >/dev/null 2>&1; then
      log "deployment/$c não existe; nada a desfazer"
      continue
    fi
    revisions="$(kube rollout history "deployment/$c" | awk '$1 ~ /^[0-9]+$/ {n++} END {print n+0}')"
    if [ "$revisions" -lt 2 ]; then
      log "deployment/$c sem revisão anterior (primeiro deploy); nada a desfazer"
      continue
    fi
    log "kubectl rollout undo deployment/$c ($revisions revisões no histórico)"
    kube rollout undo "deployment/$c"
  done
  for c in $COMPONENTS; do
    kube get "deployment/$c" >/dev/null 2>&1 || continue
    kube rollout status "deployment/$c" --timeout="$ROLLOUT_TIMEOUT"
    log "$c: imagem atual $(kube get "deployment/$c" -o jsonpath='{.spec.template.spec.containers[0].image}')"
  done
}

cmd_diagnose() {
  require_cluster
  local c
  log "pods"
  kube get pods -o wide || true
  log "eventos recentes"
  kube get events --sort-by=.lastTimestamp 2>/dev/null | tail -n 25 || true
  for c in $COMPONENTS; do
    log "fim do log de $c"
    kube logs "deployment/$c" --tail=30 --all-containers 2>&1 || true
  done
}

cmd_all() {
  cmd_build
  cmd_load
  cmd_apply
  if cmd_wait && cmd_smoke; then
    log "deploy da tag $IMAGE_TAG concluído"
    return 0
  fi
  log "deploy da tag $IMAGE_TAG falhou; iniciando rollback"
  cmd_rollback || true
  cmd_diagnose
  return 1
}

usage() {
  sed -n '2,17p' "$0" | sed 's/^# \{0,1\}//'
}

main() {
  local command="${1:-}"
  case "$command" in
    build) cmd_build ;;
    load) cmd_load ;;
    apply) cmd_apply ;;
    wait) cmd_wait ;;
    smoke) cmd_smoke ;;
    rollback) cmd_rollback ;;
    diagnose) cmd_diagnose ;;
    all) cmd_all ;;
    -h | --help | help) usage ;;
    *) usage >&2; exit 2 ;;
  esac
}

main "$@"
