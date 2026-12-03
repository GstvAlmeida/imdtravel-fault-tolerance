package br.ufrn.imd.imdtravel;

import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Cache em memória com TTL para consulta de voos (GET /flight).
 * Serve como fallback quando o AirlinesHub sofre latência alta ou fica indisponível.
 */
@Component
public class FlightCache {

    public record CacheEntry(Map<String, Object> payload, Instant fetchedAt) {
    }

    private final ConcurrentHashMap<String, CacheEntry> store = new ConcurrentHashMap<>();

    private String key(String flight, String day) {
        return flight + ":" + day;
    }

    // Armazena a última resposta válida recebida do AirlinesHub
    public void put(String flight, String day, Map<String, Object> payload) {
        if (payload != null && payload.get("priceUSD") != null) {
            store.put(key(flight, day), new CacheEntry(Map.copyOf(payload), Instant.now()));
        }
    }

    // Retorna o dado em cache apenas se ainda estiver dentro da janela de validade (maxAgeSec)
    public Optional<CacheEntry> getIfFresh(String flight, String day, long maxAgeSec) {
        CacheEntry entry = store.get(key(flight, day));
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
        Instant now = Instant.now();
        long maxObservedAgeSec = store.values().stream()
                .mapToLong(e -> Duration.between(e.fetchedAt(), now).getSeconds())
                .max()
                .orElse(-1L);

        Map<String, Object> info = new LinkedHashMap<>();
        info.put("entries", store.size());
        info.put("maxAgeSec", maxAgeSec);
        info.put("oldestEntryAgeSec", maxObservedAgeSec);
        return info;
    }
}