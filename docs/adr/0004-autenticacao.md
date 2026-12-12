# ADR 0004: JWT RS256 emitido pelo auth-service e validado pela chave pública

- **Estado:** aceita
- **Data:** 29/11/2026; convenção de códigos de erro registrada em 30/11/2026

## Contexto

O enunciado exige proteção por usuário e senha, e o usuário só pode ver os próprios vídeos. Há dois serviços que precisam
saber quem está chamando (o próprio `auth-service` e o `video-service`), e os serviços não compartilham código nem segredos.

## Decisão

O `auth-service` cadastra usuários (senha com BCrypt, custo 10, de 8 a 72 caracteres), autentica e emite um JWT assinado com
**RS256**: emissor `fiapx-auth`, validade de 3600 s, `sub` (UUID do usuário), `email` e `name`. O par RSA de 2048 bits é gerado por
[`secrets.sh`](../../infra/local/secrets.sh) e entregue como Secret; o serviço recusa subir com chave menor. A chave pública
é publicada em `/.well-known/jwks.json`, **só dentro do cluster** (a borda não repassa esse caminho). O `video-service` valida o
token pelo JWKS e exige `sub` (UUID), `email` e `exp`. Toda consulta de vídeo filtra pelo dono, e um vídeo alheio devolve 404 com corpo
idêntico ao de um id inexistente.

Convenção de erros para os quatro serviços: 401 `UNAUTHORIZED` (sem autenticação válida, onde há autenticação), 403 `FORBIDDEN`
(negado), 404 `NOT_FOUND`, 405 `METHOD_NOT_ALLOWED`, sempre com corpo `{code, message}`. O login com e-mail inexistente e com senha
errada devolve a mesma resposta (`INVALID_CREDENTIALS`) e custo parecido.

## Consequências

- Bom: nenhum segredo compartilhado entre serviços; um serviço novo valida tokens só com a chave pública.
- Bom: o isolamento entre usuários é uma condição da consulta, não um filtro opcional.
- Ruim: o token não é revogável antes de expirar (3600 s); não há refresh token nem logout no servidor.
- Ruim: a rotação da chave exigiria um período em que o JWKS publica as duas; hoje existe uma chave só.

## Alternativas consideradas

- **HS256 com segredo comum:** mais simples, mas todo serviço que valida também poderia emitir tokens. Perdeu pelo segredo
  compartilhado.
- **Sessão no servidor:** exigiria um armazenamento de sessão e uma consulta a cada chamada. Perdeu para o token sem estado.
- **Provedor de identidade externo:** resolveria usuários e rotação, mas é uma dependência externa para um sistema que deve
  rodar inteiro no cluster local.
