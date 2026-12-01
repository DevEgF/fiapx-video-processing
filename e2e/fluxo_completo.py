#!/usr/bin/env python3
"""Fluxo completo pela borda: cadastro, login, envio em paralelo, processamento, download, falha com e-mail
e isolamento entre usuários. Só biblioteca padrão.

Endereços (variáveis de ambiente, com os padrões do cluster local):
  EDGE_URL     http://localhost:30090   borda (tela e API)
  MAILPIT_URL  http://localhost:30092   API do Mailpit

Termina com "OK (9/9)" ou, na primeira falha, diz o passo, o esperado e o recebido e sai com código 1.
"""
import http.client
import io
import json
import os
import secrets
import sys
import threading
import time
import urllib.parse
import zipfile

EDGE_URL = os.environ.get("EDGE_URL", "http://localhost:30090")
MAILPIT_URL = os.environ.get("MAILPIT_URL", "http://localhost:30092")
PRAZO_PROCESSAMENTO = 120
PRAZO_EMAIL = 60
TOTAL = 9
AMOSTRA = os.path.join(os.path.dirname(os.path.abspath(__file__)), "amostras", "amostra-3s.mp4")
BOUNDARY = "----fluxo" + secrets.token_hex(8)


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


def esperar(passo, descricao, esperado, recebido):
    if esperado != recebido:
        raise Falha(f"[{passo}/{TOTAL}] {descricao}: esperado {esperado!r}, recebido {recebido!r}")


def enviar_json(metodo, caminho, dados):
    cabecalhos = {"Content-Type": "application/json"}
    return requisicao(EDGE_URL, metodo, caminho, json.dumps(dados).encode("utf-8"), cabecalhos)


def autenticado(chave):
    return {"Authorization": "Bearer " + chave}


def cadastrar_e_entrar(passo, sufixo):
    email = f"e2e-{sufixo}-{secrets.token_hex(4)}@fiapx.test"
    credencial = secrets.token_urlsafe(12)
    status, _, _ = enviar_json("POST", "/api/auth/register", {"name": f"Usuario {sufixo}", "email": email, "password": credencial})
    esperar(passo, f"cadastro de {sufixo}", 201, status)
    status, _, corpo = enviar_json("POST", "/api/auth/login", {"email": email, "password": credencial})
    esperar(passo, f"login de {sufixo}", 200, status)
    chave = (json_de(corpo) or {}).get("accessToken")
    if not chave:
        raise Falha(f"[{passo}/{TOTAL}] login de {sufixo}: resposta sem o token de acesso: {corpo[:200]!r}")
    return email, chave


def enviar_video(chave, nome, conteudo):
    cabecalho = (f"--{BOUNDARY}\r\nContent-Disposition: form-data; name=\"file\"; filename=\"{nome}\"\r\n"
                 f"Content-Type: video/mp4\r\n\r\n").encode("utf-8")
    corpo = cabecalho + conteudo + f"\r\n--{BOUNDARY}--\r\n".encode("utf-8")
    cabecalhos = {"Content-Type": f"multipart/form-data; boundary={BOUNDARY}", "Content-Length": str(len(corpo)),
                  **autenticado(chave)}
    return requisicao(EDGE_URL, "POST", "/api/videos", corpo, cabecalhos, timeout=120)


def aguardar_estado(chave, video_id, finais, prazo):
    limite = time.time() + prazo
    ultimo = None
    while time.time() < limite:
        status, _, corpo = requisicao(EDGE_URL, "GET", f"/api/videos/{video_id}", cabecalhos=autenticado(chave))
        if status == 200:
            ultimo = json_de(corpo) or {}
            if ultimo.get("status") in finais:
                return ultimo
        time.sleep(1)
    raise Falha(f"vídeo {video_id} não chegou a {sorted(finais)} em {prazo}s (último: {ultimo})")


def emails_de(destinatario):
    consulta = urllib.parse.quote("to:" + destinatario)
    status, _, corpo = requisicao(MAILPIT_URL, "GET", f"/api/v1/search?query={consulta}")
    esperar(6, "consulta ao Mailpit", 200, status)
    return json_de(corpo) or {}


def passo_ok(n, descricao):
    print(f"[{n}/{TOTAL}] {descricao}: OK", flush=True)


def principal(estado):
    with open(AMOSTRA, "rb") as arquivo:
        amostra = arquivo.read()

    # 1: dois usuários
    email_a, chave_a = cadastrar_e_entrar(1, "a")
    estado["email_a"] = email_a
    _, chave_b = cadastrar_e_entrar(1, "b")
    passo_ok(1, "cadastro e login de dois usuários")

    # 2: três envios em paralelo
    resultados = [None] * 3

    def tarefa(i):
        try:
            resultados[i] = enviar_video(chave_a, f"amostra-{i + 1}.mp4", amostra)
        except Falha as erro:
            resultados[i] = erro

    linhas = [threading.Thread(target=tarefa, args=(i,)) for i in range(3)]
    for linha in linhas:
        linha.start()
    for linha in linhas:
        linha.join()
    ids = []
    for resultado in resultados:
        if isinstance(resultado, Falha):
            raise resultado
        status, _, corpo = resultado
        esperar(2, "envio em paralelo", 202, status)
        dados = json_de(corpo) or {}
        esperar(2, "estado logo após o envio", "QUEUED", dados.get("status"))
        ids.append(dados["id"])
    passo_ok(2, "três envios em paralelo aceitos (202 QUEUED)")

    # 3: os três concluem
    concluidos = [aguardar_estado(chave_a, i, {"COMPLETED", "FAILED"}, PRAZO_PROCESSAMENTO) for i in ids]
    esperar(3, "estados finais", ["COMPLETED"] * 3, [v.get("status") for v in concluidos])
    passo_ok(3, f"os três chegam a COMPLETED em até {PRAZO_PROCESSAMENTO}s")

    # 4: o zip tem 3 PNG
    status, cabecalhos, corpo = requisicao(EDGE_URL, "GET", f"/api/videos/{ids[0]}/download", cabecalhos=autenticado(chave_a))
    esperar(4, "download do zip", 200, status)
    esperar(4, "Content-Type do download", "application/zip", cabecalhos.get("Content-Type", "").split(";")[0])
    nomes = [n for n in zipfile.ZipFile(io.BytesIO(corpo)).namelist() if n.lower().endswith(".png")]
    esperar(4, "quantidade de PNG no zip", 3, len(nomes))
    passo_ok(4, "o zip baixado tem 3 PNG")

    # 5: arquivo inválido falha com motivo
    status, _, corpo = enviar_video(chave_a, "falso.mp4", b"isto nao e um video\n" * 50)
    esperar(5, "envio do falso.mp4", 202, status)
    falso = aguardar_estado(chave_a, (json_de(corpo) or {})["id"], {"COMPLETED", "FAILED"}, PRAZO_PROCESSAMENTO)
    esperar(5, "estado do falso.mp4", "FAILED", falso.get("status"))
    if not falso.get("errorMessage"):
        raise Falha(f"[5/{TOTAL}] falso.mp4 FAILED sem motivo (errorMessage vazio)")
    passo_ok(5, "falso.mp4 chega a FAILED com motivo")

    # 6: exatamente um e-mail para o usuário
    limite = time.time() + PRAZO_EMAIL
    while time.time() < limite and emails_de(email_a).get("messages_count", 0) < 1:
        time.sleep(2)
    time.sleep(5)  # um segundo e-mail, se existisse, já teria chegado
    achados = emails_de(email_a)
    esperar(6, "e-mails para o usuário que falhou", 1, achados.get("messages_count"))
    assunto = achados["messages"][0].get("Subject", "")
    if "falso.mp4" not in assunto:
        raise Falha(f"[6/{TOTAL}] assunto do e-mail sem o nome do arquivo: {assunto!r}")
    passo_ok(6, "o Mailpit tem exatamente um e-mail para o usuário")

    # 7: o outro usuário não vê nada
    status, _, corpo = requisicao(EDGE_URL, "GET", "/api/videos", cabecalhos=autenticado(chave_b))
    esperar(7, "lista do outro usuário", 200, status)
    esperar(7, "itens do outro usuário", [], (json_de(corpo) or {}).get("items"))
    passo_ok(7, "o segundo usuário vê a lista vazia")

    # 8: e não alcança o vídeo alheio
    status, _, _ = requisicao(EDGE_URL, "GET", f"/api/videos/{ids[0]}", cabecalhos=autenticado(chave_b))
    esperar(8, "vídeo de outro usuário", 404, status)
    passo_ok(8, "vídeo de outro usuário devolve 404")

    # 9: sem token
    status, _, _ = requisicao(EDGE_URL, "GET", "/api/videos")
    esperar(9, "lista sem token", 401, status)
    passo_ok(9, "sem token devolve 401")


def limpar(estado):
    """Apaga do Mailpit só os e-mails desta execução."""
    email = estado.get("email_a")
    if not email:
        return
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
    try:
        principal(contexto)
    except Falha as erro:
        print(f"FALHOU: {erro}", file=sys.stderr)
        limpar(contexto)
        sys.exit(1)
    limpar(contexto)
    print(f"OK ({TOTAL}/{TOTAL})")
