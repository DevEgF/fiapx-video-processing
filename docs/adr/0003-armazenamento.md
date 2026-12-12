# ADR 0003: armazenamento de objetos S3 com SeaweedFS

- **Estado:** aceita
- **Data:** 29/11/2026

## Contexto

O vídeo enviado e o zip resultante passam entre serviços diferentes (o `video-service` grava e lê, o worker lê o vídeo e grava o
zip) e entre várias réplicas. Pods não compartilham disco, e um volume de contêiner some ao reiniciar. O projeto base guardava
tudo no disco do contêiner, o que impede escalar. O plano previa o MinIO, mas em 29/11/2026 a imagem oficial já não era
publicada (o repositório do Docker Hub tinha sido removido e o do Quay exigia autenticação).

## Decisão

Um servidor compatível com S3 no cluster, o **SeaweedFS 4.55** ([`infra/k8s/base/storage`](../../infra/k8s/base/storage)),
em um pod único (modo "tudo em um"), com volume de 5 Gi e credenciais do Secret `storage-credentials`. O bucket `fiapx-videos`
é criado por um `Job` idempotente. O código dos serviços usa o AWS SDK e só fala S3 (acesso por caminho, região `us-east-1`),
então o servidor pode ser trocado sem mexer nele. As chaves são `uploads/{videoId}/source.{ext}` e `outputs/{videoId}/frames.zip`,
e o nome original do arquivo nunca entra na chave.

## Consequências

- Bom: os serviços ficam sem estado e podem ter várias réplicas; o resultado do worker é visível ao `video-service`.
- Bom: a chave do zip é fixa por vídeo, então reprocessar sobrescreve em vez de duplicar.
- Ruim: um único pod de armazenamento é ponto único de falha no ambiente local; em produção seria um serviço gerenciado.
- Ruim: não há política de retenção; o volume de 5 Gi enche com o uso (`pico.py` grava cerca de 65 MB por execução).
- Ruim: o `video-service` grava o multipart em disco local antes de enviá-lo ao S3, por isso o limite de envios em andamento
  por réplica (800 MB, abaixo do `/tmp` de 1 Gi).

## Alternativas consideradas

- **MinIO:** era a escolha original, mas a imagem oficial deixou de ser publicada; as imagens reempacotadas encontradas estavam
  congeladas ou só tinham a tag `latest` (proibida pela regra de imagens fixadas por digest).
- **Volume compartilhado entre pods:** acopla os serviços ao tipo de volume e não escala para mais de um nó.
- **Guardar o arquivo no banco:** vídeos de até 200 MB inchariam o PostgreSQL e as cópias de segurança.
