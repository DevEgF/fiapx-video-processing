# Imagens da infraestrutura local

Todas fixadas por tag e digest (índice multi-arquitetura), resolvidos com
`docker buildx imagetools inspect`. A tag `latest` não é usada.

| Imagem | Tag | Digest | Para que serve |
|---|---|---|---|
| `postgres` | `17.9-alpine` | `sha256:c7526c0f6c3f30260a563d7bcf8ad778effac59a44f8ffa86678c35418338609` | Bancos `auth`, `video` e `notification` |
| `rabbitmq` | `4.2.9-management-alpine` | `sha256:02c5a810ea34181122bf9e38685c1a6b0363e41290b0ae5bef4fae7477eba6db` | Mensageria (com o plugin de management) |
| `chrislusf/seaweedfs` | `4.55` | `sha256:7ca46aeae2f223b37e5d91593c17ab37738eec6df6ab69b48a0487f7643342b9` | Armazenamento compatível com S3 (modo "tudo em um") e job que cria o bucket |
| `kindest/node` | `v1.37.0` | `sha256:a1ed56cfb0e7b93589bdf97c8cd566405a265939e3620fc4f5de89adff580ae5` | Imagem do nó do cluster kind (a padrão da versão do kind instalada); fixada em `infra/local/kind-config.yaml` |
| `axllent/mailpit` | `v1.27.10` | `sha256:b1f1be18af530d939a11ee8820b379e0c88eeec204d904bfad68862adced3a5a` | Servidor SMTP de teste |
| `prom/prometheus` | `v3.16.0` | `sha256:e04987641b57704f408e31f6373ba4138ecf27cb4a165d24aabb6c38fddd0f06` | Coleta de métricas (`infra/k8s/observability`) |
| `grafana/grafana` | `13.3.2` | `sha256:81556409ba48b2b922e0adb69a2511337d8ba7578f11962eefa6149a2d815101` | Painéis (`infra/k8s/observability`) |

### KEDA (escala automática)

Instalado pelo `infra/local/up.sh` a partir do manifesto oficial da release `v2.21.1`, conferido pelo SHA-256
`a84d4e6a53df3ad88f6a69e3288b6cbbd699746f9deaea8c7237cbc345061d58`, com as imagens trocadas por digest (versão e digests
ficam no começo do `up.sh`). A 2.21 declara suporte ao Kubernetes 1.34 a 1.36
(<https://keda.sh/docs/2.21/operate/cluster/>); o kind daqui roda 1.37.

| Imagem | Tag | Digest | Para que serve |
|---|---|---|---|
| `ghcr.io/kedacore/keda` | `2.21.1` | `sha256:d09d92c0a310e3057a3c54df387b99abf2bf31352218dbe1adcb00e807886488` | Operador (ScaledObject e HPA) |
| `ghcr.io/kedacore/keda-metrics-apiserver` | `2.21.1` | `sha256:747e376b3e80dc4f72bf4f7043f47cc4cdb56f34b1aed9531789f474996e1c84` | API de métricas externas para o HPA |
| `ghcr.io/kedacore/keda-admission-webhooks` | `2.21.1` | `sha256:5f4b0b0f7831b9f53738be85e99449a1747a5effa970305fe602455ab0f4fcd3` | Validação dos recursos do KEDA |

O servidor S3 é o SeaweedFS porque as imagens oficiais do MinIO deixaram de ser
publicadas (Docker Hub e Quay). O código dos serviços só fala S3.
