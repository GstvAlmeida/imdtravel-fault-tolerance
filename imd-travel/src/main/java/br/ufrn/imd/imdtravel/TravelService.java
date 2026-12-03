package br.ufrn.imd.imdtravel;

import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.ConnectException;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.nio.channels.UnresolvedAddressException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

@Service
public class TravelService {

    // Exceção interna para acionar Circuit Breaker e fallback quando o Exchange envia dado inválido
    private static class CorruptedExchangeResponseException extends RuntimeException {
        CorruptedExchangeResponseException(String message) {
            super(message);
        }
    }

    private final RestClient airlinesFlightClient;
    private final RestClient airlinesSellClient;
    private final RestClient exchangeClient;
    private final RestClient fidelityClient;
    private final SalesRepository salesRepository;
    private final FlightCache flightCache;
    private final ExchangeCache exchangeCache;
    private final BonusOutbox bonusOutbox;

    private final CircuitBreaker flightCB;
    private final CircuitBreaker exchangeCB;
    private final CircuitBreaker sellCB;
    private final CircuitBreaker fidelityCB;

    private final long totalBudgetMs;
    private final long flightCacheMaxAgeSec;
    private final long exchangeCacheMaxAgeSec;
    private final double exchangeMinRate;
    private final double exchangeMaxRate;

    private volatile Instant nextOutboxAttemptAt = Instant.EPOCH;
    private final Set<String> usersToReconcile = ConcurrentHashMap.newKeySet();

    public TravelService(
            @Value("${services.airlines-hub}") String airlinesUrl,
            @Value("${services.exchange}") String exchangeUrl,
            @Value("${services.fidelity}") String fidelityUrl,
            @Value("${TOTAL_REQUEST_BUDGET_MS:4500}") long totalBudgetMs,
            @Value("${CONNECT_TIMEOUT_MS:300}") long connectTimeoutMs,
            @Value("${FLIGHT_TIMEOUT_MS:800}") long flightTimeoutMs,
            @Value("${FLIGHT_CACHE_MAX_AGE_SEC:300}") long flightCacheMaxAgeSec,
            @Value("${EXCHANGE_TIMEOUT_MS:600}") long exchangeTimeoutMs,
            @Value("${EXCHANGE_CACHE_MAX_AGE_SEC:120}") long exchangeCacheMaxAgeSec,
            @Value("${EXCHANGE_MIN:5.00}") double exchangeMinRate,
            @Value("${EXCHANGE_MAX:6.00}") double exchangeMaxRate,
            @Value("${SELL_TIMEOUT_MS:1500}") long sellTimeoutMs,
            @Value("${FIDELITY_TIMEOUT_MS:500}") long fidelityTimeoutMs,
            SalesRepository salesRepository,
            FlightCache flightCache,
            ExchangeCache exchangeCache,
            BonusOutbox bonusOutbox,
            CircuitBreakerRegistry cbRegistry) {

        this.salesRepository = salesRepository;
        this.flightCache = flightCache;
        this.exchangeCache = exchangeCache;
        this.bonusOutbox = bonusOutbox;
        this.totalBudgetMs = totalBudgetMs;
        this.flightCacheMaxAgeSec = flightCacheMaxAgeSec;
        this.exchangeCacheMaxAgeSec = exchangeCacheMaxAgeSec;
        this.exchangeMinRate = exchangeMinRate;
        this.exchangeMaxRate = exchangeMaxRate;

        // Clientes HTTP dedicados com timeouts curtos específicos por operação
        this.airlinesFlightClient = buildClient(airlinesUrl, connectTimeoutMs, flightTimeoutMs);
        this.airlinesSellClient = buildClient(airlinesUrl, connectTimeoutMs, sellTimeoutMs);
        this.exchangeClient = buildClient(exchangeUrl, connectTimeoutMs, exchangeTimeoutMs);
        this.fidelityClient = buildClient(fidelityUrl, connectTimeoutMs, fidelityTimeoutMs);

        this.flightCB = cbRegistry.circuitBreaker("flight");
        this.exchangeCB = cbRegistry.circuitBreaker("exchange");
        this.sellCB = cbRegistry.circuitBreaker("sell");
        this.fidelityCB = cbRegistry.circuitBreaker("fidelity");
    }

    private RestClient buildClient(String baseUrl, long connectTimeoutMs, long readTimeoutMs) {
        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(connectTimeoutMs))
                .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(httpClient);
        factory.setReadTimeout(Duration.ofMillis(readTimeoutMs));
        return RestClient.builder()
                .baseUrl(baseUrl)
                .requestFactory(factory)
                .build();
    }

    private long remainingBudgetMs(long startNanos) {
        long elapsedMs = (System.nanoTime() - startNanos) / 1_000_000;
        return totalBudgetMs - elapsedMs;
    }

    // Deadline propagation: aborta com 504 se não houver tempo suficiente para a próxima etapa
    private void ensureBudget(long startNanos, long minNeededMs, String step, String cid) {
        long rem = remainingBudgetMs(startNanos);
        if (rem < minNeededMs) {
            CorrelationFilter.logEvent(cid, "budget.exceeded", totalBudgetMs - rem, Map.of(
                    "step", step,
                    "remainingMs", rem
            ));
            throw new ResponseStatusException(HttpStatus.GATEWAY_TIMEOUT, "request-budget-exceeded");
        }
    }

    // Distingue falha de conexão (serviço fora do ar) de timeout de leitura (omissão após processar)
    private boolean isConnectionFailure(Throwable throwable) {
        Throwable current = throwable;
        while (current != null) {
            if (current instanceof ConnectException
                    || current instanceof UnknownHostException
                    || current instanceof UnresolvedAddressException) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }

    public Map<String, Object> buyTicket(String flight, String day, String user, String cid) throws IOException {
        long startNanos = System.nanoTime();
        List<String> degradations = new ArrayList<>();

        // 1. Consulta voo (Timeout + Circuit Breaker + Fallback em cache)
        Map<String, Object> flightInfo = fetchFlight(flight, day, cid, degradations, startNanos);
        BigDecimal valueUSD = new BigDecimal(String.valueOf(flightInfo.get("priceUSD")))
                .setScale(2, RoundingMode.HALF_UP);

        // 2. Consulta câmbio (Validação semântica + Circuit Breaker + Fallback em cache)
        ensureBudget(startNanos, 400, "convert", cid);
        ExchangeCache.RateEntry exchangeInfo = fetchExchangeRate(cid, degradations);
        double rate = exchangeInfo.rate();
        String rateAsOf = exchangeInfo.asOf();

        BigDecimal valueBRL = valueUSD.multiply(BigDecimal.valueOf(rate))
                .setScale(2, RoundingMode.HALF_UP);

        // 3. Efetiva reserva do assento (Recuperação de omissão de resposta + Circuit Breaker)
        ensureBudget(startNanos, 500, "sell", cid);
        String transactionId = executeSell(flight, day, cid, degradations);

        // 4. Credita pontos (Degradação graciosa via Outbox se Fidelity cair)
        int bonus = valueUSD.intValue();
        creditBonus(user, bonus, transactionId, cid, degradations);

        boolean degraded = !degradations.isEmpty();

        Map<String, Object> responseBody = new LinkedHashMap<>();
        responseBody.put("transactionId", transactionId);
        responseBody.put("flight", flight);
        responseBody.put("day", day);
        responseBody.put("user", user);
        responseBody.put("valueUSD", valueUSD);
        responseBody.put("valueBRL", valueBRL);
        responseBody.put("rate", rate);
        responseBody.put("rateAsOf", rateAsOf);
        responseBody.put("bonus", bonus);
        responseBody.put("degraded", degraded);
        responseBody.put("degradations", List.copyOf(degradations));

        String nowIso = Instant.now().toString();
        Map<String, Object> saleRecord = new LinkedHashMap<>();
        saleRecord.put("correlationId", cid);
        saleRecord.putAll(responseBody);
        saleRecord.put("ts", nowIso);
        saleRecord.put("timestamp", nowIso);

        salesRepository.appendSale(saleRecord);
        return responseBody;
    }

    // Cenário 1 (Tempo): Timeout curto + Circuit Breaker + fallback para FlightCache
    @SuppressWarnings("unchecked")
    private Map<String, Object> fetchFlight(String flight, String day, String cid,
                                            List<String> degradations, long startNanos) {
        ensureBudget(startNanos, 200, "flight", cid);
        try {
            Map<String, Object> result = flightCB.executeSupplier(() ->
                    airlinesFlightClient.get()
                            .uri(uriBuilder -> uriBuilder.path("/flight")
                                    .queryParam("flight", flight)
                                    .queryParam("day", day)
                                    .build())
                            .header(CorrelationFilter.HEADER, cid)
                            .retrieve()
                            .body(Map.class)
            );
            flightCache.put(flight, day, result);
            return result;
        } catch (HttpClientErrorException.NotFound e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "not-found", e);
        } catch (RuntimeException e) {
            String reason = (e instanceof CallNotPermittedException) ? "circuit_open" : e.getClass().getSimpleName();
            CorrelationFilter.logEvent(cid, "flight.fallback", 0, Map.of(
                    "flight", flight,
                    "day", day,
                    "reason", reason
            ));
            return flightCache.getIfFresh(flight, day, flightCacheMaxAgeSec)
                    .map(entry -> {
                        degradations.add("FLIGHT_PRICE_FROM_CACHE");
                        return entry.payload();
                    })
                    .orElseThrow(() -> new ResponseStatusException(
                            HttpStatus.SERVICE_UNAVAILABLE, "airlineshub-flight-unavailable", e));
        }
    }

    // Cenário 3 (Resposta): Valida tipo numérico, faixa [min, max] e data antes de aceitar a taxa
    @SuppressWarnings("unchecked")
    private ExchangeCache.RateEntry fetchExchangeRate(String cid, List<String> degradations) {
        try {
            return exchangeCB.executeSupplier(() -> {
                Map<String, Object> body = exchangeClient.get()
                        .uri("/convert")
                        .header(CorrelationFilter.HEADER, cid)
                        .retrieve()
                        .body(Map.class);

                if (body == null) {
                    throw new CorruptedExchangeResponseException("empty-body");
                }

                Object rawRate = body.get("rate");
                if (!(rawRate instanceof Number numRate)) {
                    throw new CorruptedExchangeResponseException("non-numeric-rate:" + rawRate);
                }
                double rate = numRate.doubleValue();
                if (Double.isNaN(rate) || Double.isInfinite(rate) || rate < exchangeMinRate || rate > exchangeMaxRate) {
                    throw new CorruptedExchangeResponseException("rate-out-of-bounds:" + rate);
                }

                Object rawAsOf = body.get("asOf");
                if (!(rawAsOf instanceof String asOf) || asOf.isBlank()) {
                    throw new CorruptedExchangeResponseException("missing-asOf");
                }
                try {
                    Instant.parse(asOf);
                } catch (DateTimeParseException e) {
                    throw new CorruptedExchangeResponseException("invalid-asOf:" + asOf);
                }

                exchangeCache.put(rate, asOf);
                return new ExchangeCache.RateEntry(rate, asOf, Instant.now());
            });
        } catch (RuntimeException e) {
            String reason = (e instanceof CallNotPermittedException) ? "circuit_open" : e.getMessage();
            CorrelationFilter.logEvent(cid, "exchange.fallback", 0, Map.of(
                    "reason", reason != null ? reason : e.getClass().getSimpleName()
            ));
            return exchangeCache.getIfFresh(exchangeCacheMaxAgeSec)
                    .map(entry -> {
                        degradations.add("EXCHANGE_RATE_FROM_CACHE");
                        return entry;
                    })
                    .orElseThrow(() -> new ResponseStatusException(
                            HttpStatus.SERVICE_UNAVAILABLE, "exchange-unavailable", e));
        }
    }

    // Cenário 2 (Omissão): Trata read timeout/EOF como omissão após baixa no estoque, gerando ID determinístico
    @SuppressWarnings("unchecked")
    private String executeSell(String flight, String day, String cid, List<String> degradations) {
        if (!sellCB.tryAcquirePermission()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "airlineshub-sell-circuit-open");
        }
        long startNanos = System.nanoTime();
        try {
            Map<String, Object> sellResult = airlinesSellClient.post()
                    .uri("/sell")
                    .header(CorrelationFilter.HEADER, cid)
                    .body(Map.of("flight", flight, "day", day))
                    .retrieve()
                    .body(Map.class);

            long durationNanos = System.nanoTime() - startNanos;
            sellCB.onSuccess(durationNanos, TimeUnit.NANOSECONDS);

            if (sellResult != null && sellResult.get("transactionId") != null) {
                return String.valueOf(sellResult.get("transactionId"));
            }

            degradations.add("SELL_RESPONSE_OMITTED");
            return UUID.nameUUIDFromBytes(("omitted:" + cid).getBytes(StandardCharsets.UTF_8)).toString();

        } catch (HttpClientErrorException.Conflict e) {
            sellCB.releasePermission();
            throw new ResponseStatusException(HttpStatus.CONFLICT, "sold-out", e);
        } catch (HttpClientErrorException.NotFound e) {
            sellCB.releasePermission();
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "not-found", e);
        } catch (ResourceAccessException e) {
            long durationNanos = System.nanoTime() - startNanos;
            sellCB.onError(durationNanos, TimeUnit.NANOSECONDS, e);

            // Se não conseguiu sequer conectar, o assento não foi consumido -> falha segura (503)
            if (isConnectionFailure(e)) {
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "airlineshub-unreachable", e);
            }

            // Se a requisição chegou e a resposta foi omitida/cortada, assume efetivação para não perder a venda
            String syntheticTxId = UUID.nameUUIDFromBytes(("omitted:" + cid).getBytes(StandardCharsets.UTF_8)).toString();
            degradations.add("SELL_RESPONSE_OMITTED");
            CorrelationFilter.logEvent(cid, "sell.omission_recovered", durationNanos / 1_000_000, Map.of(
                    "flight", flight,
                    "day", day,
                    "syntheticTransactionId", syntheticTxId,
                    "cause", e.getCause() != null ? e.getCause().getClass().getSimpleName() : e.getClass().getSimpleName()
            ));
            return syntheticTxId;

        } catch (RuntimeException e) {
            long durationNanos = System.nanoTime() - startNanos;
            sellCB.onError(durationNanos, TimeUnit.NANOSECONDS, e);
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "airlineshub-sell-failed", e);
        }
    }

    // Cenário 4 (Crash): Se o Fidelity falhar, enfileira no BonusOutbox e conclui a venda (201 degraded=true)
    private void creditBonus(String user, int bonus, String transactionId, String cid, List<String> degradations) {
        try {
            fidelityCB.executeRunnable(() ->
                    fidelityClient.post()
                            .uri("/bonus")
                            .header(CorrelationFilter.HEADER, cid)
                            .body(Map.of("user", user, "bonus", bonus))
                            .retrieve()
                            .toBodilessEntity()
            );
        } catch (RuntimeException e) {
            String reason = (e instanceof CallNotPermittedException) ? "circuit_open" : e.getClass().getSimpleName();
            bonusOutbox.enqueue(cid, transactionId, user, bonus);
            usersToReconcile.add(user);
            degradations.add("FIDELITY_BONUS_QUEUED");
            CorrelationFilter.logEvent(cid, "fidelity.queued", 0, Map.of(
                    "user", user,
                    "bonus", bonus,
                    "transactionId", transactionId,
                    "reason", reason
            ));
        }
    }

    // Worker periódico que verifica a recuperação do Fidelity e drena os bônus pendentes
    @Scheduled(fixedDelay = 250)
    public void flushPendingBonuses() {
        if (Instant.now().isBefore(nextOutboxAttemptAt)) {
            return;
        }
        List<BonusOutbox.PendingBonus> pending = bonusOutbox.snapshot();
        if (pending.isEmpty() && usersToReconcile.isEmpty()) {
            return;
        }
        // Sonda /health antes de reenviar quando o Circuit Breaker estiver aberto
        if (fidelityCB.getState() == CircuitBreaker.State.OPEN) {
            try {
                fidelityClient.get()
                        .uri("/health")
                        .retrieve()
                        .toBodilessEntity();
                fidelityCB.transitionToHalfOpenState();
            } catch (RuntimeException ignored) {
                nextOutboxAttemptAt = Instant.now().plusMillis(250);
                return;
            }
        }
        for (BonusOutbox.PendingBonus item : pending) {
            try {
                fidelityCB.executeRunnable(() ->
                        fidelityClient.post()
                                .uri("/bonus")
                                .header(CorrelationFilter.HEADER, item.cid())
                                .body(Map.of("user", item.user(), "bonus", item.bonus()))
                                .retrieve()
                                .toBodilessEntity()
                );
                bonusOutbox.markDelivered(item);
                usersToReconcile.add(item.user());
                CorrelationFilter.logEvent(item.cid(), "fidelity.recovered", 0, Map.of(
                        "user", item.user(),
                        "bonus", item.bonus(),
                        "transactionId", item.transactionId()
                ));
            } catch (RuntimeException e) {
                nextOutboxAttemptAt = Instant.now().plusMillis(300);
                return;
            }
        }
        reconcileAffectedUsers();
    }

    // Reconciliação final: compara total esperado em /sales com totalPoints real em /points
    private void reconcileAffectedUsers() {
        if (usersToReconcile.isEmpty()) {
            return;
        }
        List<?> rawSales;
        try {
            rawSales = salesRepository.findAll();
        } catch (IOException e) {
            return;
        }

        for (String user : List.copyOf(usersToReconcile)) {
            int expectedBonus = 0;
            for (Object entry : rawSales) {
                if (entry instanceof Map<?, ?> sale && user.equals(String.valueOf(sale.get("user")))) {
                    Object b = sale.get("bonus");
                    if (b instanceof Number n) {
                        expectedBonus += n.intValue();
                    }
                }
            }

            try {
                Map<?, ?> pointsResp = fidelityClient.get()
                        .uri(uriBuilder -> uriBuilder.path("/points").queryParam("user", user).build())
                        .retrieve()
                        .body(Map.class);

                Object rawPoints = pointsResp != null
                        ? (pointsResp.get("totalPoints") != null ? pointsResp.get("totalPoints") : pointsResp.get("points"))
                        : null;
                int currentPoints = (rawPoints instanceof Number n) ? n.intValue() : 0;

                if (currentPoints < expectedBonus) {
                    int delta = expectedBonus - currentPoints;
                    String reconcileCid = "reconcile-" + user;
                    fidelityCB.executeRunnable(() ->
                            fidelityClient.post()
                                    .uri("/bonus")
                                    .header(CorrelationFilter.HEADER, reconcileCid)
                                    .body(Map.of("user", user, "bonus", delta))
                                    .retrieve()
                                    .toBodilessEntity()
                    );
                    CorrelationFilter.logEvent(reconcileCid, "fidelity.reconciled", 0, Map.of(
                            "user", user,
                            "delta", delta,
                            "expectedBonus", expectedBonus
                    ));
                } else {
                    usersToReconcile.remove(user);
                }
            } catch (RuntimeException e) {
                nextOutboxAttemptAt = Instant.now().plusMillis(300);
                return;
            }
        }
    }

    public List<?> listSales() throws IOException {
        return salesRepository.findAll();
    }

    public boolean isHealthy() {
        return salesRepository.isStorageWritable();
    }

    public Map<String, Object> getStatus() {
        Map<String, Object> breakers = new LinkedHashMap<>();
        for (CircuitBreaker cb : List.of(flightCB, exchangeCB, sellCB, fidelityCB)) {
            breakers.put(cb.getName(), Map.of(
                    "state", cb.getState().name(),
                    "failureRate", cb.getMetrics().getFailureRate(),
                    "bufferedCalls", cb.getMetrics().getNumberOfBufferedCalls(),
                    "failedCalls", cb.getMetrics().getNumberOfFailedCalls()
            ));
        }
        Map<String, Object> status = new LinkedHashMap<>();
        status.put("healthy", isHealthy());
        status.put("circuitBreakers", breakers);
        status.put("flightCache", flightCache.status(flightCacheMaxAgeSec));
        status.put("exchangeCache", exchangeCache.status(exchangeCacheMaxAgeSec));
        status.put("bonusOutbox", bonusOutbox.status());
        return status;
    }
}