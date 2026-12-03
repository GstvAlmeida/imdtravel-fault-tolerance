package br.ufrn.imd.imdtravel;

import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Guarda a última taxa de câmbio validada (Exchange).
 * Usado como fallback caso o serviço Exchange retorne dados corrompidos ou caia.
 */
@Component
public class ExchangeCache {

    public record RateEntry(double rate, String asOf, Instant fetchedAt) {
    }

    private final AtomicReference<RateEntry> latest = new AtomicReference<>();

    // Salva apenas taxas numéricas válidas e com timestamp preenchido
    public void put(double rate, String asOf) {
        if (!Double.isNaN(rate) && !Double.isInfinite(rate) && asOf != null && !asOf.isBlank()) {
            latest.set(new RateEntry(rate, asOf, Instant.now()));
        }
    }

    // Devolve a taxa armazenada se o TTL (maxAgeSec) ainda não expirou
    public Optional<RateEntry> getIfFresh(long maxAgeSec) {
        RateEntry entry = latest.get();
        if (entry == null) {
            return Optional.empty();
        }
        long ageSec = Duration.between(entry.fetchedAt(), Instant.now()).getSeconds();
        if (ageSec <= maxAgeSec) {
            return Optional.of(entry);
        }
        return Optional.empty();
    }

    public Map<String, Object> status(long maxAgeSec) {
        RateEntry entry = latest.get();
        Map<String, Object> info = new LinkedHashMap<>();
        info.put("hasEntry", entry != null);
        info.put("maxAgeSec", maxAgeSec);
        info.put("ageSec", entry != null ? Duration.between(entry.fetchedAt(), Instant.now()).getSeconds() : -1L);
        if (entry != null) {
            info.put("cachedRate", entry.rate());
            info.put("cachedAsOf", entry.asOf());
        }
        return info;
    }
}