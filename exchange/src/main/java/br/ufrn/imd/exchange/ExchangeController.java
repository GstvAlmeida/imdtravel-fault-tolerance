package br.ufrn.imd.exchange;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.lang.management.ManagementFactory;
import java.util.Map;

@RestController
public class ExchangeController {

    private final ExchangeService exchangeService;

    public ExchangeController(ExchangeService exchangeService) {
        this.exchangeService = exchangeService;
    }

    @GetMapping("/convert")
    public ResponseEntity<?> convert() {
        var snap = exchangeService.getSnapshot();
        return ResponseEntity.ok(Map.of(
                "rate", snap.rate(),
                "asOf", snap.asOf()
        ));
    }

    @GetMapping("/health")
    public ResponseEntity<?> health() {
        long uptimeS = ManagementFactory.getRuntimeMXBean().getUptime() / 1000;
        if (!exchangeService.isHealthy()) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(Map.of("status", "DOWN", "uptimeS", uptimeS));
        }
        return ResponseEntity.ok(Map.of("status", "UP", "uptimeS", uptimeS));
    }
}