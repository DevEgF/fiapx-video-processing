# ADR 0005: escala do worker pelo tamanho da fila, com KEDA

- **Estado:** aceita
- **Data:** 29/11/2026; ajustes feitos na implementação, em 01/12/2026

## Contexto

O processamento de um vídeo é pesado em CPU e leva segundos a minutos. O requisito é processar vários ao mesmo tempo e não
perder pedidos em pico. A medida de carga que importa é quantos vídeos esperam, não o uso de CPU do pod: um pod ocioso por falta de
trabalho e um pod saturado têm a mesma fila de causa.

## Decisão

O [`ScaledObject`](../../infra/k8s/scaling/scaledobject.yaml) do **KEDA 2.21.1** escala o `processing-worker` de 1 a 4 pods pelo tamanho de
`video.process`, com alvo de 2 mensagens por réplica e consulta a cada 5 s. Cada pod processa 2 vídeos ao mesmo tempo
(`app.worker.concurrency`). O gatilho conta mensagens **prontas mais não confirmadas**. O KEDA é instalado pelo
[`up.sh`](../../infra/local/up.sh) a partir do manifesto oficial, com o SHA-256 conferido e as imagens trocadas por digest.

Ajustes que a implementação impôs:

- **Janela de redução de 60 s** (`behavior.scaleDown.stabilizationWindowSeconds`): com mínimo de 1 réplica, o `cooldownPeriod` do
  KEDA só vale para a escala a zero, e quem decide a volta de N para 1 é o HPA, cujo padrão de 300 s foi reduzido.
- **O Deployment do worker não declara `replicas`**, senão cada `kubectl apply` derrubaria a escala no meio de um pico.
- **Encerramento sem perda:** o worker, ao receber SIGTERM, para de aceitar mensagens e termina os vídeos em andamento
  (`shutdown-timeout` de 630 s, `terminationGracePeriodSeconds` de 660 s, cobrindo o pior caso de 10 minutos de ffmpeg). Sem isso,
  cada redução de escala devolveria um vídeo à fila e gastaria uma das 3 entregas.
- **Endereço completo do RabbitMQ no gatilho** (`rabbitmq-management.fiapx.svc.cluster.local`): o operador do KEDA roda em outro
  namespace e o nome curto do Service não resolve de lá.
- **Credenciais sem manifesto:** o gatilho lê o usuário e a senha das variáveis do contêiner do próprio worker.

## Consequências

- Bom: a escala segue o sinal certo; medido em quatro execuções, 40 vídeos chegam a `COMPLETED` com pico de 4 réplicas, e o
  worker volta a 1 réplica entre 264 e 279 s depois do início do roteiro (os vídeos terminam entre 202 e 243 s).
- Bom: o encerramento normal não gasta entregas (medido: 15 s para terminar 2 vídeos em andamento).
- Ruim: o teto de 4 pods é do nó único do ambiente local; no pico, o nó ficou com 29% da memória pedida e 73% dos limites.
- Ruim: o KEDA 2.21 declara suporte ao Kubernetes 1.34 a 1.36 e o cluster roda 1.37: funcionou, mas está fora da faixa declarada.
- Ruim: o caminho completo do `up.sh` com a instalação do KEDA não foi exercitado de ponta a ponta; só a função `install_keda`
  foi, duas vezes seguidas.

## Alternativas consideradas

- **HPA por CPU:** não vê a fila, e a CPU só sobe depois de o pod já estar ocupado. Ficou como reserva se o KEDA não subisse no kind.
- **Número fixo de workers:** simples, mas desperdiça recursos fora do pico e não absorve o pico.
- **Escalar por requisição HTTP:** o trabalho não passa pela requisição; ela só aceita o pedido.
