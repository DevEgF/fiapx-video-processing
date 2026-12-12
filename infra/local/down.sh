#!/usr/bin/env bash
# Apaga o cluster kind "fiapx" (e tudo que existe nele, inclusive os volumes).
# O infra/local/.env é mantido: um novo "up.sh" reaproveita as mesmas credenciais.
set -euo pipefail

CLUSTER="fiapx"

if ! command -v kind >/dev/null 2>&1; then
  echo "ERRO: 'kind' não encontrado no PATH." >&2
  exit 1
fi

if kind get clusters 2>/dev/null | grep -qx "$CLUSTER"; then
  kind delete cluster --name "$CLUSTER"
else
  echo "Cluster kind '$CLUSTER' não existe; nada a fazer."
fi
