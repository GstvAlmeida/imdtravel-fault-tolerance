# IMDTravel — Tolerância a Falhas (DIMAp/UFRN) · Parte 2 (`FAULT-TOLERANT`)

Sistema distribuído de venda de passagens aéreas desenvolvido para a disciplina de **Tolerância a Falhas** (DIMAp/UFRN). Esta versão corresponde à **Parte 2 (Etapa 2 — `FAULT-TOLERANT`)**, evoluída a partir da tag `BASELINE`: o orquestrador `IMDTravel` passa a tolerar falhas de **tempo**, **omissão**, **resposta corrompida** e **crash** nas dependências externas, mantendo a consistência entre estoque, registro de vendas e pontos de fidelidade.

## Equipe

- **Gustavo Vinícius**

## Linguagem, Framework e Infraestrutura

- **Linguagem:** Java 21 (Eclipse Temurin JDK/JRE 21)
- **Framework:** Spring Boot (Spring Web MVC + `RestClient` + `@Scheduled`)
- **Resiliência:** Resilience4j (Circuit Breakers isolados), caches em memória com TTL, validação semântica, deadline propagation e Outbox Pattern persistente em disco
- **Build:** Apache Maven
- **Containerização e Orquestração:** Docker e Docker Compose com imagens oficiais `:parte2` nas dependências, variáveis `FAULT_*`, healthchecks nativos (`condition: service_healthy`) e volume nomeado (`sales-data`)

## Arquitetura do Sistema

O ambiente sobe quatro microsserviços independentes em containers distintos, sendo apenas o `IMDTravel` exposto ao hospedeiro na porta `8080` (configurável via `IMDTRAVEL_HOST_PORT`):

```text
Cliente ──POST /buyTicket──▶ IMDTravel ──1. GET  /flight ──▶ AirlinesHub  (Timeout + CB + FlightCache)
                                │      ──2. GET  /convert──▶ Exchange     (Validação + CB + ExchangeCache)
                                │      ──3. POST /sell   ──▶ AirlinesHub  (Timeout + Recuperação de Omissão + CB)
                                │      ──4. POST /bonus  ──▶ Fidelity     (CB + BonusOutbox + Reconciliação)
                                ▼
                     Registro local (/data/sales.jsonl)
                     Outbox pendente (/data/pending-bonuses.tsv)