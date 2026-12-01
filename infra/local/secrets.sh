#!/usr/bin/env bash
# Gera os valores secretos em infra/local/.env (só os que ainda não existem) e cria/atualiza
# os Secrets do namespace "fiapx". Idempotente: rodar de novo não troca valores já gerados.
# Nenhum valor vai para a saída do terminal nem para arquivo versionado: o .env é ignorado
# pelo git e os Secrets são montados a partir de arquivos temporários 0600 removidos por trap.
set -euo pipefail

CONTEXT="kind-fiapx"
NAMESPACE="fiapx"
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ENV_FILE="${FIAPX_ENV_FILE:-${SCRIPT_DIR}/.env}"

umask 077
TMP_DIR="$(mktemp -d)"
trap 'rm -rf "$TMP_DIR"' EXIT

touch "$ENV_FILE"
chmod 600 "$ENV_FILE"

# Lê o valor de uma chave do .env (sem "source": o arquivo não é executado).
get_value() {
  local line
  line="$(grep -E "^${1}=" "$ENV_FILE" | tail -n 1 || true)"
  printf '%s' "${line#*=}"
}

# Acrescenta ao .env a chave que ainda não existe (ou está vazia), com o valor gerado.
ensure_value() { # <chave> <comando gerador...>
  local key="$1"
  shift
  if [ -z "$(get_value "$key")" ]; then
    printf '%s=%s\n' "$key" "$("$@")" >> "$ENV_FILE"
    echo "Gerado ${key} em ${ENV_FILE##*/}"
  fi
}

gen_password() { openssl rand -hex 24; }
gen_access_key() { openssl rand -hex 10; }


for key in POSTGRES_PASSWORD AUTH_DB_PASSWORD VIDEO_DB_PASSWORD NOTIFICATION_DB_PASSWORD RABBITMQ_PASSWORD STORAGE_SECRET_KEY GRAFANA_ADMIN_PASSWORD; do
  ensure_value "$key" gen_password
done
ensure_value STORAGE_ACCESS_KEY gen_access_key

if [ -z "$(get_value JWT_PRIVATE_KEY_B64)" ] || [ -z "$(get_value JWT_PUBLIC_KEY_B64)" ]; then
  # Par novo: remove restos de uma geração incompleta antes de gravar.
  grep -v -E '^(JWT_PRIVATE_KEY_B64|JWT_PUBLIC_KEY_B64)=' "$ENV_FILE" > "$TMP_DIR/env.sem-jwt" || true
  openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -out "$TMP_DIR/private.pem" 2>/dev/null
  openssl pkey -in "$TMP_DIR/private.pem" -pubout -out "$TMP_DIR/public.pem" 2>/dev/null
  {
    cat "$TMP_DIR/env.sem-jwt"
    printf 'JWT_PRIVATE_KEY_B64=%s\n' "$(openssl base64 -A -in "$TMP_DIR/private.pem")"
    printf 'JWT_PUBLIC_KEY_B64=%s\n' "$(openssl base64 -A -in "$TMP_DIR/public.pem")"
  } > "$TMP_DIR/env.novo"
  cp "$TMP_DIR/env.novo" "$ENV_FILE"
  rm -f "$TMP_DIR/private.pem" "$TMP_DIR/public.pem"
  echo "Gerado o par RSA 2048 do JWT em ${ENV_FILE##*/}"
fi

KUBECTL=(kubectl --context "$CONTEXT")

# apply_secret <nome> <argumentos de "kubectl create secret generic">: sem ecoar valores.
apply_secret() {
  local name="$1"
  shift
  "${KUBECTL[@]}" -n "$NAMESPACE" create secret generic "$name" "$@" --dry-run=client -o yaml \
    | "${KUBECTL[@]}" apply -f - >/dev/null
  echo "Secret/${name} aplicado"
}

{
  for key in POSTGRES_PASSWORD AUTH_DB_PASSWORD VIDEO_DB_PASSWORD NOTIFICATION_DB_PASSWORD; do
    printf '%s=%s\n' "$key" "$(get_value "$key")"
  done
} > "$TMP_DIR/postgres"
apply_secret postgres-credentials --from-env-file="$TMP_DIR/postgres"

printf 'RABBITMQ_PASSWORD=%s\n' "$(get_value RABBITMQ_PASSWORD)" > "$TMP_DIR/rabbitmq"
apply_secret rabbitmq-credentials --from-env-file="$TMP_DIR/rabbitmq"

{
  printf 'STORAGE_ACCESS_KEY=%s\n' "$(get_value STORAGE_ACCESS_KEY)"
  printf 'STORAGE_SECRET_KEY=%s\n' "$(get_value STORAGE_SECRET_KEY)"
} > "$TMP_DIR/storage"
apply_secret storage-credentials --from-env-file="$TMP_DIR/storage"

printf 'GRAFANA_ADMIN_PASSWORD=%s\n' "$(get_value GRAFANA_ADMIN_PASSWORD)" > "$TMP_DIR/grafana"
apply_secret grafana-credentials --from-env-file="$TMP_DIR/grafana"

get_value JWT_PRIVATE_KEY_B64 | openssl base64 -d -A > "$TMP_DIR/private.pem"
get_value JWT_PUBLIC_KEY_B64 | openssl base64 -d -A > "$TMP_DIR/public.pem"
apply_secret jwt-keys --from-file=private.pem="$TMP_DIR/private.pem" --from-file=public.pem="$TMP_DIR/public.pem"
