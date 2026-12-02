#!/usr/bin/env bash
# Confere a plataforma local (cluster kind "fiapx"): sete verificações, uma linha cada.
# Imprime "OK (7/7)" e sai com 0 se todas passarem; caso contrário sai com 1.
# Limpa o que cria (mensagens, objeto, e-mail, tabela) e deixa as filas vazias.
# Pode ser executado várias vezes seguidas.
set -uo pipefail

CONTEXT="kind-fiapx"
NAMESPACE="fiapx"
# Os endereços podem ser trocados por variável de ambiente (usado para testar o caminho de falha).
RMQ_API="${FIAPX_RMQ_API:-http://localhost:30091/api}"
MAILPIT_API="${FIAPX_MAILPIT_API:-http://localhost:30092/api/v1}"
PROMETHEUS_API="${FIAPX_PROMETHEUS_API:-http://localhost:30094}"
GRAFANA_API="${FIAPX_GRAFANA_API:-http://localhost:30093}"
BUCKET="fiapx-videos"
QUEUES="video.process video.process.dlq video.status video.notification video.notification.dlq"

KUBECTL=(kubectl --context "$CONTEXT" -n "$NAMESPACE")
TOKEN="verify-$(date +%s)-$$"
TOTAL=7
PASSED=0
DETAIL=""

# ---------------------------------------------------------------- utilitários

secret_value() { # <secret> <chave>
  "${KUBECTL[@]}" get secret "$1" -o "jsonpath={.data.$2}" 2>/dev/null | openssl base64 -d -A 2>/dev/null
}

rmq() { # <args do curl...>: chamada autenticada à API de management
  curl -s -m 20 -u "fiapx:${RMQ_PW}" -H 'content-type: application/json' "$@"
}

rmq_purge() { # <fila>: falha se a API não responder (a limpeza no trap ignora o resultado)
  rmq -f -X DELETE "$RMQ_API/queues/%2F/$1/contents" >/dev/null 2>&1
}

rmq_publish() { # <chave de roteamento> <payload>: imprime "true" se roteou
  rmq -f -X POST "$RMQ_API/exchanges/%2F/fiapx.video/publish" \
    -d "{\"properties\":{\"delivery_mode\":2},\"routing_key\":\"$1\",\"payload\":\"$2\",\"payload_encoding\":\"string\"}" \
    | python3 -I -c 'import json,sys; print(str(json.load(sys.stdin).get("routed")).lower())' 2>/dev/null
}

rmq_get() { # <fila> <ackmode>: imprime a quantidade de mensagens recebidas (0 = fila vazia)
  # Erro da API ou resposta que não é uma lista JSON: retorna 1 e não imprime nada,
  # para nunca ser confundido com fila vazia.
  local body
  body="$(rmq -f -X POST "$RMQ_API/queues/%2F/$1/get" \
    -d "{\"count\":1,\"ackmode\":\"$2\",\"encoding\":\"auto\"}")" || return 1
  printf '%s' "$body" | python3 -I -c 'import json,sys; d=json.load(sys.stdin); assert isinstance(d, list); print(len(d))' 2>/dev/null
}

psql_as() { # <usuário> <senha> <banco> <sql>: roda dentro do pod, por TCP (exige senha)
  "${KUBECTL[@]}" exec postgres-0 -- sh -c \
    'PGPASSWORD="$2" psql -h "$(hostname -i)" -U "$1" -d "$3" -v ON_ERROR_STOP=1 -tA -c "$4"' \
    sh "$1" "$2" "$3" "$4" 2>&1
}

wait_ready() { # <pod> <segundos>
  local pod="$1" limit="$2" i=0
  while [ "$i" -lt "$limit" ]; do
    if "${KUBECTL[@]}" wait --for=condition=Ready "pod/$pod" --timeout=5s >/dev/null 2>&1; then
      return 0
    fi
    i=$((i + 5))
    sleep 1
  done
  return 1
}

cleanup() {
  # Melhor esforço: não altera o código de saída.
  if [ -n "${RMQ_PW:-}" ]; then
    for q in $QUEUES; do rmq_purge "$q" || true; done
  fi
  if [ -n "${VIDEO_PW:-}" ]; then
    psql_as video "$VIDEO_PW" video "DROP TABLE IF EXISTS verify_probe" >/dev/null 2>&1 || true
  fi
  curl -s -m 10 -X DELETE "$MAILPIT_API/search?query=subject:$TOKEN" >/dev/null 2>&1 || true
}
trap cleanup EXIT

run_check() { # <número> <descrição> <função>
  local n="$1" desc="$2" fn="$3"
  DETAIL=""
  if "$fn"; then
    echo "  ok     $n/$TOTAL  $desc"
    PASSED=$((PASSED + 1))
  else
    echo "  FALHA  $n/$TOTAL  $desc${DETAIL:+ -- $DETAIL}"
  fi
}

# ---------------------------------------------------------------- credenciais

RMQ_PW="$(secret_value rabbitmq-credentials RABBITMQ_PASSWORD)"
AUTH_PW="$(secret_value postgres-credentials AUTH_DB_PASSWORD)"
VIDEO_PW="$(secret_value postgres-credentials VIDEO_DB_PASSWORD)"
NOTIFICATION_PW="$(secret_value postgres-credentials NOTIFICATION_DB_PASSWORD)"

# ---------------------------------------------------------------- verificações

# 1. Três bancos; cada usuário só entra no seu.
check_databases() {
  local dbs out db pw other
  dbs="$("${KUBECTL[@]}" exec postgres-0 -- psql -U postgres -tAc \
    "SELECT datname FROM pg_database WHERE datname IN ('auth','video','notification') ORDER BY 1" 2>&1)" \
    || { DETAIL="PostgreSQL inacessível"; return 1; }
  [ "$(printf '%s' "$dbs" | tr '\n' ' ')" = "auth notification video" ] \
    || { DETAIL="bancos encontrados: $(printf '%s' "$dbs" | tr '\n' ' ')"; return 1; }
  for db in auth video notification; do
    case "$db" in
      auth) pw="$AUTH_PW" ;;
      video) pw="$VIDEO_PW" ;;
      notification) pw="$NOTIFICATION_PW" ;;
    esac
    out="$(psql_as "$db" "$pw" "$db" "SELECT current_user")"
    [ "$out" = "$db" ] || { DETAIL="usuário $db não entra no banco $db"; return 1; }
    for other in auth video notification; do
      [ "$other" = "$db" ] && continue
      # A recusa tem de ser por permissão, não por outro erro (pod fora do ar, por exemplo).
      if out="$(psql_as "$db" "$pw" "$other" "SELECT 1")"; then
        DETAIL="usuário $db conseguiu entrar no banco $other"
        return 1
      fi
      case "$out" in
        *"permission denied for database"*) ;;
        *) DETAIL="usuário $db no banco $other: recusa por motivo inesperado: $out"; return 1 ;;
      esac
    done
  done
  return 0
}

# 2. As cinco filas existem e são quorum; as duas filas de eventos do video-service (video.status e video.process.dlq)
# têm a policy de entregas ilimitadas (delivery-limit -1) e as outras três não têm policy (mantêm o x-delivery-limit delas).
check_queues() {
  local out q
  out="$("${KUBECTL[@]}" exec rabbitmq-0 -c rabbitmq -- rabbitmqctl -q list_queues name type 2>&1 | grep -v '^name')" \
    || { DETAIL="rabbitmqctl falhou"; return 1; }
  [ "$(printf '%s\n' "$out" | grep -c .)" = "5" ] || { DETAIL="esperava 5 filas, veio: $(printf '%s' "$out" | tr '\n' ';')"; return 1; }
  for q in $QUEUES; do
    printf '%s\n' "$out" | grep -Eq "^${q}[[:space:]]+quorum$" || { DETAIL="fila $q ausente ou não é quorum"; return 1; }
  done
  local policies
  policies="$("${KUBECTL[@]}" exec rabbitmq-0 -c rabbitmq -- rabbitmqctl -q list_queues name policy effective_policy_definition 2>&1)" \
    || { DETAIL="rabbitmqctl list_queues (policy) falhou"; return 1; }
  for q in video.status video.process.dlq; do
    printf '%s\n' "$policies" | grep -E "^${q}[[:space:]]" | grep -Eq 'delivery-limit[^-0-9]*-1' \
      || { DETAIL="fila $q sem a policy delivery-limit -1: $(printf '%s' "$policies" | grep -E "^${q}[[:space:]]")"; return 1; }
  done
  for q in video.process video.notification video.notification.dlq; do
    printf '%s\n' "$policies" | grep -E "^${q}[[:space:]]" | grep -q 'delivery-limit' \
      && { DETAIL="fila $q não deveria ter policy de delivery-limit"; return 1; }
  done
  # O KEDA lê o tamanho de video.process para escalar o worker: o operador e a API de métricas têm de estar disponíveis.
  local d ready
  for d in keda-operator keda-metrics-apiserver keda-admission; do
    ready="$("${KUBECTL[@]}" -n keda get deployment "$d" -o jsonpath='{.status.availableReplicas}' 2>/dev/null || true)"
    [ "${ready:-0}" -ge 1 ] 2>/dev/null || { DETAIL="KEDA: deployment $d indisponível (rode infra/local/up.sh)"; return 1; }
  done
  return 0
}

# 3. Roteamento e limite de entregas: três entregas no total, depois a DLQ.
check_delivery_limit() {
  local routed n=0 i got in_dlq=0
  rmq_purge video.process && rmq_purge video.process.dlq || { DETAIL="API de management inacessível"; return 1; }
  routed="$(rmq_publish video.uploaded verify-entrega)"
  [ "$routed" = "true" ] || { DETAIL="mensagem não roteada para video.process"; return 1; }
  for i in 1 2 3 4 5; do
    got="$(rmq_get video.process ack_requeue_true)" || { DETAIL="falha na API ao ler video.process"; return 1; }
    [ "$got" = "1" ] || break
    n=$((n + 1))
  done
  [ "$n" = "3" ] || { DETAIL="entregas em video.process: $n (esperado 3)"; return 1; }
  for i in 1 2 3 4 5 6 7 8 9 10; do
    got="$(rmq_get video.process.dlq ack_requeue_false)" || { DETAIL="falha na API ao ler video.process.dlq"; return 1; }
    if [ "$got" = "1" ]; then in_dlq=1; break; fi
    sleep 1
  done
  [ "$in_dlq" = "1" ] || { DETAIL="mensagem não chegou em video.process.dlq"; return 1; }
  got="$(rmq_get video.process ack_requeue_true)" || { DETAIL="falha na API ao conferir a quarta entrega"; return 1; }
  [ "$got" = "0" ] || { DETAIL="houve quarta entrega em video.process"; return 1; }
  return 0
}

# 4. Armazenamento S3: grava, lê e apaga com credencial; sem credencial é negado.
check_storage() {
  local out
  out="$("${KUBECTL[@]}" exec storage-0 -- sh -c '
    set -u
    H="http://localhost:8333"
    S="--aws-sigv4 aws:amz:us-east-1:s3 --user $AWS_ACCESS_KEY_ID:$AWS_SECRET_ACCESS_KEY"
    B="$1"; K="verify/$2.txt"
    printf "conteudo-%s" "$2" > /tmp/verify-obj.txt
    c() { curl -s -m 20 -o /tmp/verify-out.txt -w "%{http_code}" "$@"; }
    r=$(c $S -I "$H/$B");                                  [ "$r" = 200 ] || { echo "bucket ausente ($r)"; exit 1; }
    r=$(c $S -X PUT -T /tmp/verify-obj.txt "$H/$B/$K");    [ "$r" = 200 ] || { echo "gravação falhou ($r)"; exit 1; }
    r=$(c $S "$H/$B/$K");                                  [ "$r" = 200 ] || { echo "leitura falhou ($r)"; exit 1; }
    cmp -s /tmp/verify-obj.txt /tmp/verify-out.txt         || { echo "conteudo diferente"; exit 1; }
    r=$(c "$H/$B/$K");                                     [ "$r" = 403 ] || { echo "acesso sem credencial não negado ($r)"; exit 1; }
    r=$(c --aws-sigv4 aws:amz:us-east-1:s3 --user "inexistente:$AWS_SECRET_ACCESS_KEY" "$H/$B/$K")
                                                           [ "$r" = 403 ] || { echo "credencial errada não negada ($r)"; exit 1; }
    r=$(c $S -X DELETE "$H/$B/$K");                        [ "$r" = 204 ] || { echo "exclusão falhou ($r)"; exit 1; }
    rm -f /tmp/verify-obj.txt /tmp/verify-out.txt
  ' sh "$BUCKET" "$TOKEN" 2>&1)" || { DETAIL="$out"; return 1; }
  return 0
}

# 5. E-mail enviado ao SMTP do Mailpit aparece na API do Mailpit.
check_mailpit() {
  local i count=0
  "${KUBECTL[@]}" exec storage-0 -- sh -c '
    { sleep 1
      printf "EHLO verify\r\n"; sleep 0.5
      printf "MAIL FROM:<verify@fiapx.local>\r\n"; sleep 0.5
      printf "RCPT TO:<destino@fiapx.local>\r\n"; sleep 0.5
      printf "DATA\r\n"; sleep 0.5
      printf "From: verify@fiapx.local\r\nTo: destino@fiapx.local\r\nSubject: %s\r\n\r\nteste da plataforma\r\n.\r\n" "$1"; sleep 1
      printf "QUIT\r\n"; sleep 0.5
    } | nc -w 10 mailpit 1025 >/dev/null
  ' sh "$TOKEN" >/dev/null 2>&1
  for i in 1 2 3 4 5 6 7 8 9 10; do
    count="$(curl -s -m 10 "$MAILPIT_API/search?query=subject:$TOKEN" \
      | python3 -I -c 'import json,sys; print(json.load(sys.stdin).get("messages_count", 0))' 2>/dev/null || echo 0)"
    [ "${count:-0}" -ge 1 ] 2>/dev/null && return 0
    sleep 1
  done
  DETAIL="e-mail não apareceu em $MAILPIT_API/messages"
  return 1
}

# 6. Persistência: apaga os pods do PostgreSQL e do RabbitMQ; dados continuam.
check_persistence() {
  local out i up=0 got
  out="$(psql_as video "$VIDEO_PW" video "DROP TABLE IF EXISTS verify_probe; CREATE TABLE verify_probe(id int, marca text); INSERT INTO verify_probe VALUES (1, '$TOKEN')")" \
    || { DETAIL="não criou a tabela de teste: $out"; return 1; }
  rmq_purge video.status || { DETAIL="API de management inacessível"; return 1; }
  [ "$(rmq_publish video.processing.completed verify-persistente)" = "true" ] \
    || { DETAIL="mensagem não roteada para video.status"; return 1; }

  "${KUBECTL[@]}" delete pod postgres-0 rabbitmq-0 --wait=true >/dev/null 2>&1 \
    || { DETAIL="não conseguiu apagar os pods"; return 1; }
  wait_ready postgres-0 180 || { DETAIL="postgres-0 não voltou"; return 1; }
  wait_ready rabbitmq-0 240 || { DETAIL="rabbitmq-0 não voltou"; return 1; }

  out="$(psql_as video "$VIDEO_PW" video "SELECT marca FROM verify_probe WHERE id = 1")"
  [ "$out" = "$TOKEN" ] || { DETAIL="tabela/linha do PostgreSQL perdida"; return 1; }

  for i in 1 2 3 4 5 6 7 8 9 10 11 12 13 14 15 16 17 18 19 20 21 22 23 24 25 26 27 28 29 30; do
    if check_queues >/dev/null 2>&1; then up=1; break; fi
    sleep 2
  done
  [ "$up" = "1" ] || { DETAIL="filas não voltaram"; return 1; }
  got=0
  for i in 1 2 3 4 5; do
    got="$(rmq_get video.status ack_requeue_false)" || got=erro   # a API pode demorar a voltar
    [ "$got" = "1" ] && break
    sleep 1
  done
  [ "$got" = "1" ] || { DETAIL="mensagem persistente perdida em video.status"; return 1; }
  return 0
}

check_observability() {
  local health dashboards
  curl -sf -m 10 "$PROMETHEUS_API/-/ready" >/dev/null 2>&1 || { DETAIL="Prometheus não está pronto ($PROMETHEUS_API/-/ready)"; return 1; }
  health="$(curl -sf -m 10 "$GRAFANA_API/api/health" 2>/dev/null \
    | python3 -I -c 'import json,sys; print(json.load(sys.stdin).get("database"))' 2>/dev/null)"
  [ "$health" = "ok" ] || { DETAIL="Grafana não está saudável ($GRAFANA_API/api/health)"; return 1; }
  # O painel provisionado aparece na busca, sem login.
  dashboards="$(curl -sf -m 10 "$GRAFANA_API/api/search?query=FIAP" 2>/dev/null \
    | python3 -I -c 'import json,sys; print(sum(1 for d in json.load(sys.stdin) if d.get("uid") == "fiapx-processamento"))' 2>/dev/null)"
  [ "$dashboards" = "1" ] || { DETAIL="o painel 'FIAP X' não aparece no Grafana"; return 1; }
  return 0
}

# ---------------------------------------------------------------- execução

echo "Verificando a plataforma local (contexto $CONTEXT, namespace $NAMESPACE)..."
run_check 1 "bancos auth, video e notification; cada usuário só entra no seu" check_databases
run_check 2 "cinco filas, todas quorum, a policy sem limite de entregas nas duas filas de eventos e o KEDA disponível" check_queues
run_check 3 "roteamento e limite: três entregas, depois video.process.dlq" check_delivery_limit
run_check 4 "bucket $BUCKET grava, lê e apaga com credencial; sem credencial é negado" check_storage
run_check 5 "e-mail enviado ao SMTP aparece na API do Mailpit" check_mailpit
run_check 6 "Prometheus pronto e Grafana saudável, com o painel provisionado" check_observability
run_check 7 "dados sobrevivem à recriação dos pods do PostgreSQL e do RabbitMQ" check_persistence

if [ "$PASSED" -eq "$TOTAL" ]; then
  echo "OK ($PASSED/$TOTAL)"
  exit 0
fi
echo "FALHOU ($PASSED/$TOTAL)"
exit 1
