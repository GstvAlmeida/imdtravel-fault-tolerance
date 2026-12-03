package br.ufrn.imd.imdtravel;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.HttpClientErrorException;

import java.time.Duration;
import java.util.Map;

/**
 * Configura os Circuit Breakers isolados para cada dependência externa
 * (flight, exchange, sell, fidelity), evitando falha em cascata.
 */
@Configuration
public class ResilienceConfig {

    @Bean
    public CircuitBreakerRegistry circuitBreakerRegistry(
            @Value("${CB_SLIDING_WINDOW_SIZE:5}") int windowSize,
            @Value("${CB_MIN_CALLS:3}") int minCalls,
            @Value("${CB_FAILURE_THRESHOLD:50}") float failureThreshold,
            @Value("${CB_WAIT_OPEN_MS:5000}") long waitOpenMs,
            @Value("${CB_HALF_OPEN_CALLS:2}") int halfOpenCalls) {

        // Janela deslizante baseada em contagem: abre o circuito após >= 50% de falhas
        CircuitBreakerConfig config = CircuitBreakerConfig.custom()
                .slidingWindowType(CircuitBreakerConfig.SlidingWindowType.COUNT_BASED)
                .slidingWindowSize(windowSize)
                .minimumNumberOfCalls(minCalls)
                .failureRateThreshold(failureThreshold)
                .waitDurationInOpenState(Duration.ofMillis(waitOpenMs))
                .permittedNumberOfCallsInHalfOpenState(halfOpenCalls)
                .automaticTransitionFromOpenToHalfOpenEnabled(true)
                // Erros de negócio (404 voo inexistente, 409 esgotado) não devem abrir o circuito
                .ignoreExceptions(
                        HttpClientErrorException.NotFound.class,
                        HttpClientErrorException.Conflict.class
                )
                .build();

        CircuitBreakerRegistry registry = CircuitBreakerRegistry.of(config);

        // Registra em log estruturado toda mudança de estado (CLOSED -> OPEN -> HALF_OPEN)
        for (String name : new String[]{"flight", "exchange", "sell", "fidelity"}) {
            CircuitBreaker cb = registry.circuitBreaker(name);
            cb.getEventPublisher().onStateTransition(event ->
                    CorrelationFilter.logEvent("system", "circuit_breaker.transition", 0, Map.of(
                            "breaker", name,
                            "from", event.getStateTransition().getFromState().name(),
                            "to", event.getStateTransition().getToState().name()
                    ))
            );
        }

        return registry;
    }
}