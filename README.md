$readme = @'
# IMDTravel — Tolerância a Falhas (DIMAp/UFRN) · Parte 1 (`BASELINE`)

Sistema distribuído de venda de passagens aéreas desenvolvido para a disciplina de **Tolerância a Falhas** (DIMAp/UFRN). Esta versão corresponde à **Parte 1 (Etapa 1 — `BASELINE`)**: o sistema completo, instrumentado com logs estruturados e correlação de requisições, operando sem nenhum mecanismo de tolerância a falhas (sem timeouts customizados, retries, cache, fallback ou filas assíncronas).

## Equipe

- **Gustavo Vinícius**

## Linguagem, Framework e Infraestrutura

- **Linguagem:** Java 21 (Eclipse Temurin JDK/JRE 21)
- **Framework:** Spring Boot (Spring Web MVC + `RestClient`)
- **Build:** Apache Maven
- **Containerização e Orquestração:** Docker e Docker Compose (rede interna isolada, healthchecks nativos com `condition: service_healthy` e volume nomeado para persistência local)

## Arquitetura do Sistema

O ambiente sobe quatro microsserviços independentes em containers distintos, sendo apenas o `IMDTravel` exposto ao hospedeiro na porta `8080`:

```text
Cliente ──POST /buyTicket──▶ IMDTravel ──1. GET  /flight ──▶ AirlinesHub
                                │      ──2. GET  /convert──▶ Exchange
                                │      ──3. POST /sell   ──▶ AirlinesHub
                                │      ──4. POST /bonus  ──▶ Fidelity
                                ▼
                     Registro local (/data/sales.jsonl)