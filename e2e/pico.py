#!/usr/bin/env python3
"""Prova de pico pela borda: 40 vídeos pesados em CPU, escala automática do processing-worker, queda de um worker e
queda do RabbitMQ no meio do serviço. Só biblioteca padrão; precisa do ffmpeg e do kubectl na máquina.

Roteiro:
  (a) 30 envios, 10 em paralelo, todos 202 (503 com Retry-After é repetido depois da espera pedida);
  (b) com a fila ainda cheia e mais de uma réplica no ar, apaga um pod do worker (encerramento normal);
  (c) RabbitMQ a zero réplicas, 10 envios (todos 202), 20 s de espera, volta a uma réplica;
  (d) espera os 40 chegarem a COMPLETED.

Confere: 40 de 40 COMPLETED (nenhum FAILED nem sumido, todos com frameCount > 0); pico de réplicas prontas do worker
maior que 1; volta a 1 réplica em até 5 min depois do fim; filas de mensagens mortas vazias; nenhum e-mail de falha.
Sempre devolve o RabbitMQ a uma réplica antes de sair, inclusive em erro ou Ctrl+C.

Variáveis de ambiente (opcionais):
  EDGE_URL       http://localhost:30090   borda
  MAILPIT_URL    http://localhost:30092   API do Mailpit
  KUBE_CONTEXT   kind-fiapx               contexto do kubectl
  NAMESPACE      fiapx                    namespace
  PICO_RESOLUCAO 1920x1080                resolução da amostra
  PICO_FPS       480                      quadros por segundo da amostra
  PICO_DURACAO   60                       segundos da amostra (um quadro PNG por segundo)

Amostra: gerada na hora com o ffmpeg da máquina, cor lisa. Pesada em CPU, leve em disco e em memória: o vídeo tem
cerca de 1 MiB e o zip cerca de 0,5 MiB (60 quadros), mas o ffmpeg decodifica 28 800 quadros por vídeo. Resolução
maior estoura os 768 Mi do worker (a 4K o contêiner é morto por falta de memória). Comando:
  ffmpeg -f lavfi -i color=c=0x203a5a:s=<resolução>:r=<fps>:d=<duração> -c:v libx264 -preset ultrafast -crf 32 \
         -pix_fmt yuv420p amostra.mp4

Termina com "OK: 40/40, pico de N réplicas" ou, na primeira falha, diz o que faltou e sai com código 1.
"""
import http.client
import json
import os
import secrets
import shutil
import subprocess
import sys
import tempfile
import threading
import time
import urllib.parse
from concurrent.futures import ThreadPoolExecutor

EDGE_URL = os.environ.get("EDGE_URL", "http://localhost:30090")
MAILPIT_URL = os.environ.get("MAILPIT_URL", "http://localhost:30092")
KUBE_CONTEXT = os.environ.get("KUBE_CONTEXT", "kind-fiapx")
NAMESPACE = os.environ.get("NAMESPACE", "fiapx")
RESOLUCAO = os.environ.get("PICO_RESOLUCAO", "1920x1080")
FPS = int(os.environ.get("PICO_FPS", "480"))
DURACAO = int(os.environ.get("PICO_DURACAO", "60"))

LOTE_A = 30
LOTE_C = 10
TOTAL_VIDEOS = LOTE_A + LOTE_C
PARALELO = 10
ESPERA_REPLICAS = 180      # s para aparecer mais de uma réplica pronta antes de apagar um pod (b)
ESPERA_BROKER_FORA = 20    # s com o RabbitMQ fora (c)
PRAZO_CONCLUSAO = 600      # s para os 40 chegarem a COMPLETED (d)
PRAZO_VOLTA = 300          # s para voltar a 1 réplica depois do fim
MAX_REPETICOES_503 = 60
BOUNDARY = "----pico" + secrets.token_hex(8)


class Falha(Exception):
    pass


def requisicao(base, metodo, caminho, corpo=None, cabecalhos=None, timeout=60):
    url = urllib.parse.urlsplit(base)
    conexao = http.client.HTTPConnection(url.hostname, url.port or 80, timeout=timeout)
    try:
        conexao.request(metodo, caminho, body=corpo, headers=cabecalhos or {})
        resposta = conexao.getresponse()
        return resposta.status, dict(resposta.getheaders()), resposta.read()
    except OSError as erro:
        raise Falha(f"sem resposta de {base}{caminho}: {erro}")
    finally:
        conexao.close()


def json_de(corpo):
    try:
        return json.loads(corpo.decode("utf-8"))
    except ValueError:
        return None


def kubectl(*argumentos, tolerar=False, timeout=240):
    comando = ["kubectl", "--context", KUBE_CONTEXT, "--namespace", NAMESPACE, *argumentos]
    try:
        processo = subprocess.run(comando, capture_output=True, text=True, timeout=timeout)
    except (OSError, subprocess.TimeoutExpired) as erro:
        if tolerar:
            return None
        raise Falha(f"kubectl {' '.join(argumentos)}: {erro}")
    if processo.returncode != 0:
        if tolerar:
            return None
        raise Falha(f"kubectl {' '.join(argumentos)} falhou: {processo.stderr.strip()[:300]}")
    return processo.stdout


def cadastrar_e_entrar():
    email = f"pico-{secrets.token_hex(4)}@fiapx.test"
    credencial = secrets.token_urlsafe(12)
    cabecalhos = {"Content-Type": "application/json"}
    dados = json.dumps({"name": "Usuario pico", "email": email, "password": credencial}).encode("utf-8")
    status, _, _ = requisicao(EDGE_URL, "POST", "/api/auth/register", dados, cabecalhos)
    if status != 201:
        raise Falha(f"cadastro: esperado 201, recebido {status}")
    dados = json.dumps({"email": email, "password": credencial}).encode("utf-8")
    status, _, corpo = requisicao(EDGE_URL, "POST", "/api/auth/login", dados, cabecalhos)
    chave = (json_de(corpo) or {}).get("accessToken") if status == 200 else None
    if not chave:
        raise Falha(f"login: esperado 200 com token, recebido {status}")
    return email, chave


def gerar_amostra(pasta):
    if shutil.which("ffmpeg") is None:
        raise Falha("o ffmpeg não está no PATH; ele é pré-requisito desta prova (gera a amostra de vídeo)")
    caminho = os.path.join(pasta, "amostra-pico.mp4")
    fonte = f"color=c=0x203a5a:s={RESOLUCAO}:r={FPS}:d={DURACAO}"
    processo = subprocess.run(["ffmpeg", "-nostdin", "-hide_banner", "-loglevel", "error", "-f", "lavfi", "-i", fonte,
                               "-c:v", "libx264", "-preset", "ultrafast", "-crf", "32", "-pix_fmt", "yuv420p", "-y",
                               caminho], capture_output=True, text=True)
    if processo.returncode != 0:
        raise Falha(f"ffmpeg não gerou a amostra: {processo.stderr.strip()[:300]}")
    with open(caminho, "rb") as arquivo:
        return arquivo.read()


class Amostrador(threading.Thread):
    """Amostra as réplicas prontas do worker a cada 2 s, do começo ao fim."""

    def __init__(self, inicio):
        super().__init__(daemon=True)
        self.inicio = inicio
        self.parar = threading.Event()
        self.pontos = []  # (segundos, prontas, desejadas)

    def run(self):
        while not self.parar.is_set():
            saida = kubectl("get", "deployment", "processing-worker", "-o",
                            "jsonpath={.status.readyReplicas}/{.spec.replicas}", tolerar=True, timeout=20)
            if saida is not None:
                prontas, _, desejadas = saida.strip().partition("/")
                self.pontos.append((time.time() - self.inicio, int(prontas or 0), int(desejadas or 0)))
            self.parar.wait(2)

    def pico(self):
        return max((p[1] for p in self.pontos), default=0)

    def ultimo(self):
        return self.pontos[-1] if self.pontos else None

    def linha_do_tempo(self):
        trechos, anterior = [], None
        for segundos, prontas, _ in self.pontos:
            if prontas != anterior:
                trechos.append(f"{segundos:.0f}s={prontas}")
                anterior = prontas
        return " ".join(trechos)


def enviar_video(chave, nome, conteudo, contador):
    """Envia um vídeo com Content-Length. 503 com Retry-After é repetido depois da espera pedida."""
    cabecalho = (f"--{BOUNDARY}\r\nContent-Disposition: form-data; name=\"file\"; filename=\"{nome}\"\r\n"
                 f"Content-Type: video/mp4\r\n\r\n").encode("utf-8")
    corpo = cabecalho + conteudo + f"\r\n--{BOUNDARY}--\r\n".encode("utf-8")
    cabecalhos = {"Content-Type": f"multipart/form-data; boundary={BOUNDARY}", "Content-Length": str(len(corpo)),
                  "Authorization": "Bearer " + chave}
    for _ in range(MAX_REPETICOES_503):
        status, resposta, dados = requisicao(EDGE_URL, "POST", "/api/videos", corpo, cabecalhos, timeout=120)
        if status == 503:
            with contador["trava"]:
                contador["repeticoes"] += 1
            espera = resposta.get("Retry-After", "2")
            time.sleep(min(float(espera) if espera.replace(".", "", 1).isdigit() else 2.0, 15.0))
            continue
        if status != 202:
            raise Falha(f"envio de {nome}: esperado 202, recebido {status}: {dados[:200]!r}")
        return (json_de(dados) or {}).get("id")
    raise Falha(f"envio de {nome}: 503 persistente depois de {MAX_REPETICOES_503} tentativas")


def enviar_lote(chave, amostra, prefixo, quantidade, contador):
    with ThreadPoolExecutor(max_workers=PARALELO) as grupo:
        futuros = [grupo.submit(enviar_video, chave, f"{prefixo}-{i + 1:02d}.mp4", amostra, contador)
                   for i in range(quantidade)]
        ids = [futuro.result() for futuro in futuros]
    if not all(ids):
        raise Falha(f"lote {prefixo}: resposta 202 sem id")
    return ids


def listar_videos(chave):
    status, _, corpo = requisicao(EDGE_URL, "GET", "/api/videos?size=100", cabecalhos={"Authorization": "Bearer " + chave})
    if status != 200:
        raise Falha(f"lista de vídeos: esperado 200, recebido {status}")
    return {v["id"]: v for v in (json_de(corpo) or {}).get("items", [])}


def pods_do_worker():
    saida = kubectl("get", "pods", "-l", "app.kubernetes.io/name=processing-worker", "-o",
                    "jsonpath={range .items[?(@.status.phase=='Running')]}{.metadata.name}{'\\n'}{end}")
    return [linha for linha in saida.split("\n") if linha.strip()]


def filas_do_broker():
    saida = kubectl("exec", "rabbitmq-0", "-c", "rabbitmq", "--", "sh", "-c", "rabbitmqctl -q list_queues name messages")
    filas = {}
    for linha in saida.splitlines():
        partes = linha.split()
        if len(partes) == 2 and partes[1].isdigit():
            filas[partes[0]] = int(partes[1])
    return filas


def devolver_broker():
    """Sempre deixa o RabbitMQ com uma réplica, pronto."""
    kubectl("scale", "statefulset", "rabbitmq", "--replicas=1", tolerar=True)
    kubectl("rollout", "status", "statefulset/rabbitmq", "--timeout=240s", tolerar=True, timeout=260)


def principal(estado):
    t0 = time.time()
    estado["inicio"] = t0
    marcas = []

    def marca(texto):
        marcas.append(f"{time.time() - t0:.0f}s {texto}")
        print(f"[{time.time() - t0:5.0f}s] {texto}", flush=True)

    with tempfile.TemporaryDirectory() as pasta:
        marca(f"gerando a amostra ({RESOLUCAO}, {FPS} quadros/s, {DURACAO}s)")
        amostra = gerar_amostra(pasta)
        marca(f"amostra pronta: {len(amostra) / 1024:.0f} KiB")

    email, chave = cadastrar_e_entrar()
    estado["email"] = email
    amostrador = Amostrador(time.time())
    estado["amostrador"] = amostrador
    amostrador.start()
    contador = {"trava": threading.Lock(), "repeticoes": 0}

    # (a) 30 envios, 10 em paralelo
    ids = enviar_lote(chave, amostra, "pico-a", LOTE_A, contador)
    marca(f"(a) {LOTE_A} envios aceitos (202), {PARALELO} em paralelo")

    # (b) apaga um pod do worker com a fila ainda cheia e mais de uma réplica no ar
    limite = time.time() + ESPERA_REPLICAS
    while time.time() < limite and amostrador.pico() < 2:
        time.sleep(2)
    pendentes = [v for v in listar_videos(chave).values() if v.get("status") not in ("COMPLETED", "FAILED")]
    pods = pods_do_worker()
    if amostrador.pico() >= 2 and len(pods) > 1 and pendentes:
        kubectl("delete", "pod", pods[-1], "--wait=false")
        marca(f"(b) pod {pods[-1]} apagado com {len(pods)} réplicas no ar e {len(pendentes)} vídeos pendentes")
    else:
        marca(f"(b) sem mais de uma réplica no ar (pico {amostrador.pico()}): nada a apagar")

    # (c) RabbitMQ a zero réplicas, 10 envios, 20 s, volta
    kubectl("scale", "statefulset", "rabbitmq", "--replicas=0")
    estado["broker_derrubado"] = True
    kubectl("wait", "--for=delete", "pod/rabbitmq-0", "--timeout=120s", tolerar=True, timeout=140)
    marca("(c) RabbitMQ sem réplicas")
    ids += enviar_lote(chave, amostra, "pico-c", LOTE_C, contador)
    marca(f"(c) {LOTE_C} envios aceitos (202) com o RabbitMQ fora")
    time.sleep(ESPERA_BROKER_FORA)
    devolver_broker()
    estado["broker_derrubado"] = False
    marca("(c) RabbitMQ de volta com uma réplica")

    # (d) espera os 40 em COMPLETED
    limite = time.time() + PRAZO_CONCLUSAO
    ultimos = {}
    while time.time() < limite:
        try:
            ultimos = listar_videos(chave)
        except Falha:
            time.sleep(3)
            continue
        estados = [ultimos.get(i, {}).get("status") for i in ids]
        if any(e == "FAILED" for e in estados) or all(e == "COMPLETED" for e in estados):
            break
        time.sleep(3)
    marca("(d) fim da espera pelos vídeos")

    concluidos = [i for i in ids if ultimos.get(i, {}).get("status") == "COMPLETED"]
    faltas = []
    if len(ids) != TOTAL_VIDEOS or len(set(ids)) != TOTAL_VIDEOS:
        faltas.append(f"ids aceitos: {len(set(ids))} distintos de {TOTAL_VIDEOS}")
    if len(concluidos) != TOTAL_VIDEOS:
        resumo = {}
        for i in ids:
            situacao = ultimos.get(i, {}).get("status", "SUMIDO")
            resumo[situacao] = resumo.get(situacao, 0) + 1
        faltas.append(f"{len(concluidos)}/{TOTAL_VIDEOS} em COMPLETED (situação: {resumo})")
    sem_quadros = [i for i in concluidos if not (ultimos[i].get("frameCount") or 0) > 0]
    if sem_quadros:
        faltas.append(f"{len(sem_quadros)} vídeos COMPLETED sem frameCount")

    # volta a 1 réplica
    limite = time.time() + PRAZO_VOLTA
    volta = None
    while time.time() < limite:
        ultimo = amostrador.ultimo()
        if ultimo and ultimo[1] == 1 and ultimo[2] == 1:
            volta = time.time() - t0
            break
        time.sleep(3)
    pico = amostrador.pico()
    if pico <= 1:
        faltas.append(f"o worker não escalou (pico de {pico} réplica)")
    if volta is None:
        faltas.append(f"o worker não voltou a 1 réplica em {PRAZO_VOLTA}s (última amostra: {amostrador.ultimo()})")
    else:
        marca("worker de volta a 1 réplica")

    filas = filas_do_broker()
    for fila in ("video.process.dlq", "video.notification.dlq"):
        if filas.get(fila, -1) != 0:
            faltas.append(f"fila {fila} com {filas.get(fila, 'valor desconhecido')} mensagens (esperado 0)")
    status, _, corpo = requisicao(MAILPIT_URL, "GET", "/api/v1/search?query=" + urllib.parse.quote("to:" + email))
    enviados = (json_de(corpo) or {}).get("messages_count", 0) if status == 200 else None
    if enviados != 0:
        faltas.append(f"e-mails de falha para {email}: {enviados} (esperado 0)")

    amostrador.parar.set()
    print(f"Repetições por 503: {contador['repeticoes']}")
    print("Linha do tempo (segundos=réplicas prontas): " + amostrador.linha_do_tempo())
    print("Marcos: " + "; ".join(marcas))
    if faltas:
        raise Falha("; ".join(faltas))
    print(f"OK: {len(concluidos)}/{TOTAL_VIDEOS}, pico de {pico} réplicas")


def limpar(estado):
    amostrador = estado.get("amostrador")
    if amostrador:
        amostrador.parar.set()
    # Sempre devolve o RabbitMQ a uma réplica, inclusive em erro ou Ctrl+C.
    devolver_broker()
    email = estado.get("email")
    if email:
        try:
            requisicao(MAILPIT_URL, "DELETE", "/api/v1/search?query=" + urllib.parse.quote("to:" + email))
        except Falha:
            pass


if __name__ == "__main__":
    # No Windows o console usa outra codificação: força UTF-8 para os acentos saírem certos.
    for fluxo in (sys.stdout, sys.stderr):
        if hasattr(fluxo, "reconfigure"):
            fluxo.reconfigure(encoding="utf-8")
    contexto = {}
    codigo = 0
    try:
        principal(contexto)
    except Falha as erro:
        print(f"FALHOU: {erro}", file=sys.stderr)
        codigo = 1
    except KeyboardInterrupt:
        print("FALHOU: interrompido", file=sys.stderr)
        codigo = 130
    finally:
        limpar(contexto)
    sys.exit(codigo)
