package br.ufrn.imd.airlineshub;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.lang.management.ManagementFactory;
import java.util.Map;

@RestController
public class AirlinesController {

    private final CatalogService catalogService;

    public AirlinesController(CatalogService catalogService) {
        this.catalogService = catalogService;
    }

    public record SellRequest(String flight, String day) {}

    @GetMapping("/flight")
    public ResponseEntity<?> getFlight(@RequestParam String flight, @RequestParam String day) {
        var item = catalogService.getFlight(flight, day);
        if (item == null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body(Map.of("error", "flight-not-found"));
        }
        return ResponseEntity.ok(Map.of(
                "flight", item.flight,
                "day", item.day,
                "priceUSD", item.priceUSD,
                "seatsAvailable", item.seatsAvailable
        ));
    }

    @PostMapping("/sell")
    public ResponseEntity<?> sell(@RequestBody SellRequest req) throws InterruptedException {
        var outcome = catalogService.sell(req.flight(), req.day());
        if (!outcome.found()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body(Map.of("error", "flight-not-found"));
        }
        if (!outcome.sold()) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(Map.of("error", "sold-out"));
        }
        return ResponseEntity.status(HttpStatus.CREATED).body(Map.of(
                "transactionId", outcome.transactionId(),
                "seatsRemaining", outcome.seatsRemaining()
        ));
    }

    @GetMapping("/health")
    public ResponseEntity<?> health() {
        long uptimeS = ManagementFactory.getRuntimeMXBean().getUptime() / 1000;
        if (!catalogService.isHealthy()) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(Map.of("status", "DOWN", "uptimeS", uptimeS));
        }
        return ResponseEntity.ok(Map.of("status", "UP", "uptimeS", uptimeS));
    }
}