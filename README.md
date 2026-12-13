$readme = @'
# IMDTravel — Tolerância a Falhas (DIMAp/UFRN) · Parte 3 (Avaliação Experimental)

Sistema distribuído de venda de passagens aéreas desenvolvido para a disciplina de **Tolerância a Falhas** (DIMAp/UFRN). O repositório consolida as três etapas do projeto:

- **Tag `BASELINE` (Parte 1):** Orquestração síncrona sem mecanismos de tolerância a falhas.
- **Tag `FAULT-TOLERANT` (Parte 2):** Orquestrador resiliente contra falhas de **tempo**, **omissão**, **resposta corrompida** e **crash** nas dependências externas.
- **Branch `main` (Parte 3):** Avaliação experimental reprodutível (`BASELINE` vs. `FAULT-TOLERANT`), relatório técnico, evidências extraídas dos logs com `X-Correlation-Id` e vídeo de apresentação.

## Entregáveis da Parte 3

- **Relatório Técnico (PDF):** `https://drive.google.com/file/d/1Fn2lV9O2iv7qxp63wDCyjZiZyUBbS6BB/view?usp=drive_link`
- **Vídeo de Apresentação (~20 min):** `https://drive.google.com/file/d/1l9l8nda3maPB75Nm0hmvC08vI2H4VxmG/view?usp=drive_link`
- **Script Reprodutível:** [`evidencias/executar-parte3.ps1`](evidencias/executar-parte3.ps1)
- **Evidências Experimentais e Logs:** [`evidencias/`](evidencias/)

## Equipe

- **Gustavo Vinícius**

## Linguagem, Framework e Infraestrutura

- **Linguagem:** Java 21 (Eclipse Temurin JDK/JRE 21)
- **Framework:** Spring Boot (Spring Web MVC + `RestClient` + `@Scheduled`)
- **Resiliência:** Resilience4j (Circuit Breakers isolados), caches em memória com TTL, validação semântica estrita, deadline propagation (`TOTAL_REQUEST_BUDGET_MS=8000`) e Outbox Pattern persistente em disco
- **Build:** Apache Maven
- **Containerização e Orquestração:** Docker e Docker Compose com imagens oficiais `:parte2` nas dependências, variáveis `FAULT_*`, healthchecks nativos (`condition: service_healthy`) e volume nomeado (`sales-data`)

## Arquitetura do Sistema (`FAULT-TOLERANT`)

O ambiente sobe quatro microsserviços independentes em containers distintos, sendo apenas o `IMDTravel` exposto ao hospedeiro na porta `8080` (configurável via `IMDTRAVEL_HOST_PORT`):

```text
Cliente ──POST /buyTicket──▶ IMDTravel ──1. GET  /flight ──▶ AirlinesHub  (Timeout + CB + FlightCache)
                                │      ──2. GET  /convert──▶ Exchange     (Validação + CB + ExchangeCache)
                                │      ──3. POST /sell   ──▶ AirlinesHub  (Timeout + Recuperação de Omissão + CB)
                                │      ──4. POST /bonus  ──▶ Fidelity     (CB + BonusOutbox + Reconciliação)
                                ▼
                     Registro local (/data/sales.jsonl)
                     Outbox pendente (/data/pending-bonuses.tsv)