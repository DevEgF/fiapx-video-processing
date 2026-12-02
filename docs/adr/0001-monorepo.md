# ADR 0001: um repositório, um projeto Gradle por serviço

- **Estado:** aceita
- **Data:** 29/11/2026

## Contexto

O enunciado pede um sistema com mais de uma parte (identidade, envio, processamento, aviso) e aceita "projeto(s)" no
GitHub. Uma entrega com um repositório por serviço exigiria, para cada um, criar o repositório, gravar o segredo do Sonar,
registrar o runner e manter a proteção de branch. Os quatro serviços também compartilham um contrato de eventos que precisa
ficar em um lugar só.

## Decisão

Um repositório (`fiapx-video-processing`) com um projeto Gradle por serviço em `services/`, uma borda em `edge/`, a
infraestrutura em `infra/` e os contratos em `contracts/events/`. As versões ficam em
[`gradle/libs.versions.toml`](../../gradle/libs.versions.toml) e o que é comum aos serviços (JDK 17, testes, JaCoCo com gate de 80%
de linhas, Sonar) está no plugin de convenção [`fiapx.service-conventions`](../../buildSrc/src/main/kotlin/fiapx.service-conventions.gradle.kts),
para o `build.gradle.kts` de cada serviço listar só as suas dependências. Os serviços **não compartilham código**: o que os une
é o contrato dos eventos, e cada serviço tem as suas classes e testa contra os mesmos exemplos JSON.

## Consequências

- Bom: uma criação de repositório, um segredo, um runner e um CI; o contrato de eventos e os manifestos mudam junto com o código
  que os usa, no mesmo pull request.
- Bom: o plugin de convenção evita quatro cópias do mesmo bloco de build.
- Ruim: o CI roda os testes dos quatro serviços mesmo quando só um muda; as imagens são construídas em paralelo (uma por
  componente, com os checks `imagem / <componente>`).
- Ruim: nada impede, tecnicamente, que um serviço passe a importar classes de outro; a regra "não compartilham código" é de
  disciplina, apoiada em os projetos Gradle não dependerem uns dos outros.

## Alternativas consideradas

- **Um repositório por serviço:** seria o caminho mais fiel ao isolamento, mas multiplica a configuração e separa o contrato
  de eventos do código. Perdeu pelo custo de operar cinco repositórios para um sistema pequeno.
- **Uma biblioteca compartilhada entre os serviços:** reduziria o código repetido dos eventos, mas acoplaria os serviços na
  versão da biblioteca. Perdeu para a repetição controlada, protegida pelo teste de contrato.
