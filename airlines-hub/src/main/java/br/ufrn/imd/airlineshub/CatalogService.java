package br.ufrn.imd.airlineshub;

import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;

@Service
public class CatalogService {

    @Value("#{'${catalog.flights}'.split(',')}")
    private List<String> flights;

    @Value("#{'${catalog.days}'.split(',')}")
    private List<String> days;

    @Value("${catalog.initial-seats}")
    private int initialSeats;

    public static class FlightInventory {
        public final String flight;
        public final String day;
        public final double priceUSD;
        public int seatsAvailable;

        public FlightInventory(String flight, String day, double priceUSD, int seatsAvailable) {
            this.flight = flight;
            this.day = day;
            this.priceUSD = priceUSD;
            this.seatsAvailable = seatsAvailable;
        }
    }

    private final Map<String, FlightInventory> inventory = new ConcurrentHashMap<>();

    @PostConstruct
    public void init() {
        for (int f = 0; f < flights.size(); f++) {
            String flight = flights.get(f).trim();
            for (int d = 0; d < days.size(); d++) {
                String day = days.get(d).trim();
                // Preço determinístico baseado no índice do voo e do dia
                double deterministicPrice = 150.0 + (f * 75.0) + (d * 20.0);
                inventory.put(key(flight, day), new FlightInventory(flight, day, deterministicPrice, initialSeats));
            }
        }
    }

    private String key(String flight, String day) {
        return flight + "::" + day;
    }

    public FlightInventory getFlight(String flight, String day) {
        return inventory.get(key(flight, day));
    }

    public record SellOutcome(boolean found, boolean sold, String transactionId, int seatsRemaining) {}

    public SellOutcome sell(String flight, String day) throws InterruptedException {
        FlightInventory item = inventory.get(key(flight, day));
        if (item == null) {
            return new SellOutcome(false, false, null, 0);
        }

        // Latência simulada entre 300ms e 900ms FORA do lock para não serializar threads
        long delayMs = ThreadLocalRandom.current().nextLong(300, 901);
        Thread.sleep(delayMs);

        // Região crítica apenas para verificar e decrementar o assento com segurança
        synchronized (item) {
            if (item.seatsAvailable <= 0) {
                return new SellOutcome(true, false, null, 0);
            }
            item.seatsAvailable -= 1;
            return new SellOutcome(true, true, UUID.randomUUID().toString(), item.seatsAvailable);
        }
    }

    public boolean isHealthy() {
        return !inventory.isEmpty() && inventory.values().stream().allMatch(i -> i.seatsAvailable >= 0);
    }
}