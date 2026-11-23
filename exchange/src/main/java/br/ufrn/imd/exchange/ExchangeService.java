package br.ufrn.imd.exchange;

import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.concurrent.ThreadLocalRandom;

@Service
public class ExchangeService {

    @Value("${exchange.initial-rate:5.50}")
    private double initialRate;

    private double currentRate;
    private Instant asOf;

    @PostConstruct
    public synchronized void init() {
        this.currentRate = initialRate;
        this.asOf = Instant.now();
    }

    @Scheduled(fixedRate = 10000, initialDelay = 10000)
    public synchronized void walkRate() {
        // Variação aleatória de até ±0,3% (-0.003 a +0.003)
        double deltaPct = ThreadLocalRandom.current().nextDouble(-0.003, 0.0030001);
        double next = currentRate * (1.0 + deltaPct);
        // Mantém estritamente na faixa [5.00, 6.00]
        next = Math.max(5.00, Math.min(6.00, next));
        this.currentRate = BigDecimal.valueOf(next).setScale(4, RoundingMode.HALF_UP).doubleValue();
        this.asOf = Instant.now();
    }

    public record RateSnapshot(double rate, String asOf) {}

    public synchronized RateSnapshot getSnapshot() {
        return new RateSnapshot(currentRate, asOf.toString());
    }

    public synchronized boolean isHealthy() {
        return currentRate >= 5.00 && currentRate <= 6.00 && asOf != null;
    }
}