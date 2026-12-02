# ADR 0006: Prometheus e Grafana no cluster

- **Estado:** aceita
- **Data:** 29/11/2026; implementada em 01/12/2026

## Contexto

Para saber se o sistema aguenta um pico é preciso ver a fila, as réplicas do worker, o tempo de processamento e o outbox
pendente, ao vivo e depois do fato. A Fase 4 usava o New Relic, que exigia conta externa e licença.

## Decisão

**Prometheus e Grafana rodando no próprio cluster** ([`infra/k8s/observability/`](../../infra/k8s/observability)).

- O Prometheus (v3.16.0, retenção de 6 h, coleta a cada 5 s) descobre os pods do namespace pela anotação `prometheus.io/scrape` e lê
  `/actuator/prometheus` de cada serviço, que **só é alcançável dentro do cluster**: a borda não o repassa. Do RabbitMQ coleta
  só a família de métricas por fila. O acesso ao cluster é por `Role` e `RoleBinding` do namespace, sem `ClusterRole`.
- O Grafana tem a fonte de dados e o painel `fiapx-processamento` provisionados por ConfigMap, abre sem login (só leitura) e atualiza
  a cada 5 s. A senha do administrador é gerada por `secrets.sh` em um Secret.
- Métricas de negócio: `fiapx_videos_uploaded_total`, `fiapx_videos_processed_total{result}`, `fiapx_video_processing_seconds`,
  `fiapx_outbox_pending` e `fiapx_notifications_sent_total{result}`. Nenhum rótulo carrega id de vídeo ou de usuário, e-mail
  ou nome de arquivo (cardinalidade baixa e sem dado pessoal).
- Logs em JSON (formato Logstash do Spring Boot) só no cluster; fora dele o formato de texto continua.

## Consequências

- Bom: roda inteiro offline e sem conta externa; as métricas mostram a escala do KEDA durante o pico.
- Bom: o endpoint de métricas e o Actuator não ficam expostos ao usuário.
- Ruim: a retenção de 6 h e o volume efêmero descartam o histórico quando o pod reinicia.
- Ruim: o Grafana anônimo é aceitável só em ambiente local; em produção exigiria autenticação.

## Alternativas consideradas

- **New Relic (como na Fase 4):** exige conta externa e chave de licença; perdeu para uma pilha que cabe inteira no cluster.
- **Só logs:** mostram o que aconteceu, mas não a evolução da fila e da escala no tempo.
- **Prometheus Operator:** mais completo, porém com recursos de nível de cluster (CRDs, `ClusterRole`) que não se justificam para
  um namespace.
