#!/usr/bin/env bash
# Runner self-hosted do GitHub Actions para o deploy no kind local (workflow Deploy).
#
# O runner é registrado neste repositório, com os rótulos "self-hosted,fiapx-kind", e roda como o usuário atual
# (sem serviço do sistema). Fica instalado fora do repositório (padrão: ~/actions-runner-fiapx). O repositório é
# público e o runner é esta máquina: mantenha-o ligado só durante o deploy (start ... stop).
#
# Uso:
#   infra/local/runner.sh install   # baixa o runner (versão fixada, SHA-256 conferido) e o registra
#   infra/local/runner.sh start     # sobe o runner em segundo plano
#   infra/local/runner.sh status    # estado local e no GitHub (só lê)
#   infra/local/runner.sh stop      # para o processo
#   infra/local/runner.sh remove    # para e remove o registro no GitHub
#
# Requer o GitHub CLI (gh) autenticado com administração no repositório; install e start também exigem docker,
# kind e kubectl no PATH (o deploy usa os três). Linux e macOS; no Windows, instale o runner pelo passo a passo
# oficial (Settings > Actions > Runners) com o rótulo fiapx-kind e o bash do Git no PATH.
set -euo pipefail

REPO="${RUNNER_REPO:-DevEgF/fiapx-video-processing}"
RUNNER_VERSION="${RUNNER_VERSION:-2.338.2}"
RUNNER_HOME="${RUNNER_HOME:-$HOME/actions-runner-fiapx}"
RUNNER_LABELS="fiapx-kind"

log() { printf '%s\n' "$*"; }
die() { printf 'erro: %s\n' "$*" >&2; exit 1; }

need() { command -v "$1" >/dev/null 2>&1 || die "'$1' não encontrado no PATH"; }

platform() {
  local os arch
  case "$(uname -s)" in
    Darwin) os="osx" ;;
    Linux) os="linux" ;;
    *) die "sistema não suportado por este script: $(uname -s) (veja o cabeçalho)" ;;
  esac
  case "$(uname -m)" in
    arm64 | aarch64) arch="arm64" ;;
    x86_64 | amd64) arch="x64" ;;
    *) die "arquitetura não suportada: $(uname -m)" ;;
  esac
  printf '%s-%s' "$os" "$arch"
}

sha256_of() {
  if command -v sha256sum >/dev/null 2>&1; then
    sha256sum "$1" | awk '{print $1}'
  else
    shasum -a 256 "$1" | awk '{print $1}'
  fi
}

# Baixa o pacote uma vez e confere o SHA-256 publicado na release. A saída padrão é só o caminho do pacote.
download_runner() {
  local plat file url expected actual
  plat="$(platform)"
  file="actions-runner-${plat}-${RUNNER_VERSION}.tar.gz"
  mkdir -p "$RUNNER_HOME/cache"
  if [ ! -f "$RUNNER_HOME/cache/$file" ]; then
    url="https://github.com/actions/runner/releases/download/v${RUNNER_VERSION}/${file}"
    log "baixando $file" >&2
    curl -fsSL "$url" -o "$RUNNER_HOME/cache/$file.part"
    mv "$RUNNER_HOME/cache/$file.part" "$RUNNER_HOME/cache/$file"
  fi
  expected="$(gh api "repos/actions/runner/releases/tags/v${RUNNER_VERSION}" --jq .body |
    sed -n "s/.*BEGIN SHA ${plat} -->\([0-9a-f]\{64\}\)<!-- END SHA ${plat}.*/\1/p" | head -n 1)"
  [ -n "$expected" ] || die "não encontrei o SHA-256 de ${plat} na release v${RUNNER_VERSION}"
  actual="$(sha256_of "$RUNNER_HOME/cache/$file")"
  if [ "$expected" != "$actual" ]; then
    rm -f "$RUNNER_HOME/cache/$file"
    die "SHA-256 do runner não confere; o arquivo foi removido"
  fi
  printf '%s' "$RUNNER_HOME/cache/$file"
}

runner_pid() {
  # O Runner.Listener é o processo que mantém a sessão com o GitHub.
  pgrep -f "$RUNNER_HOME/bin/Runner.Listener" | head -n 1 || true
}

cmd_install() {
  local tarball token
  need gh
  need docker
  need kind
  need kubectl
  need curl
  if [ -f "$RUNNER_HOME/.runner" ]; then
    log "runner já registrado em $RUNNER_HOME"
    return 0
  fi
  gh api "repos/$REPO" --jq .full_name >/dev/null 2>&1 || die "repositório $REPO não encontrado (ou sem acesso)"
  tarball="$(download_runner)"
  tar -xzf "$tarball" -C "$RUNNER_HOME"
  # O token de registro vale poucos minutos; fica só nesta variável e nunca é impresso nem gravado.
  token="$(gh api -X POST "repos/$REPO/actions/runners/registration-token" --jq .token)"
  (
    cd "$RUNNER_HOME"
    ./config.sh --unattended \
      --url "https://github.com/$REPO" \
      --token "$token" \
      --name "$(hostname -s)-fiapx" \
      --labels "$RUNNER_LABELS" \
      --work _work \
      --replace >/dev/null
  )
  log "runner registrado em $REPO com os rótulos self-hosted,$RUNNER_LABELS"
}

cmd_start() {
  local pid
  need gh
  need docker
  need kind
  need kubectl
  [ -f "$RUNNER_HOME/.runner" ] || die "runner não registrado; rode 'install' antes"
  pid="$(runner_pid)"
  if [ -n "$pid" ]; then
    log "já está rodando (pid $pid)"
    return 0
  fi
  (
    cd "$RUNNER_HOME"
    nohup ./run.sh >>"$RUNNER_HOME/runner.log" 2>&1 </dev/null &
  )
  log "iniciado (log em $RUNNER_HOME/runner.log); pare com 'stop' quando o deploy terminar"
}

cmd_stop() {
  if [ -z "$(runner_pid)" ]; then
    log "não está rodando"
    return 0
  fi
  pkill -f "$RUNNER_HOME/run.sh" 2>/dev/null || true
  pkill -f "$RUNNER_HOME/run-helper.sh" 2>/dev/null || true
  pkill -f "$RUNNER_HOME/bin/Runner.Listener" 2>/dev/null || true
  log "parado"
}

cmd_status() {
  local pid remote
  need gh
  pid="$(runner_pid)"
  remote="$(gh api "repos/$REPO/actions/runners" \
    --jq '[.runners[] | "\(.name)=\(.status)\(if .busy then " (ocupado)" else "" end)"] | join(", ")' 2>/dev/null || true)"
  if [ -n "$pid" ]; then
    pid="pid $pid"
  else
    pid="parado"
  fi
  log "$REPO: local=$pid github=${remote:-nenhum runner}"
}

cmd_remove() {
  local token
  need gh
  cmd_stop
  if [ -f "$RUNNER_HOME/.runner" ]; then
    token="$(gh api -X POST "repos/$REPO/actions/runners/remove-token" --jq .token)"
    (cd "$RUNNER_HOME" && ./config.sh remove --token "$token" >/dev/null)
    log "registro removido"
  else
    log "runner não estava registrado"
  fi
}

main() {
  case "${1:-}" in
    install) cmd_install ;;
    start) cmd_start ;;
    stop) cmd_stop ;;
    status) cmd_status ;;
    remove) cmd_remove ;;
    *) die "uso: $0 install|start|stop|status|remove" ;;
  esac
}

main "$@"
