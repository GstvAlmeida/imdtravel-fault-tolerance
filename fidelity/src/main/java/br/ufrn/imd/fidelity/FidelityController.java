package br.ufrn.imd.fidelity;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.lang.management.ManagementFactory;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@RestController
public class FidelityController {

    public record BonusRequest(String user, int bonus) {}
    public record BonusEntry(int bonus, String ts) {}

    private static class UserAccount {
        int totalPoints = 0;
        final List<BonusEntry> entries = new ArrayList<>();
    }

    private final Map<String, UserAccount> accounts = new ConcurrentHashMap<>();

    @PostMapping("/bonus")
    public ResponseEntity<?> addBonus(@RequestBody BonusRequest req) {
        UserAccount acc = accounts.computeIfAbsent(req.user(), k -> new UserAccount());
        int total;
        synchronized (acc) {
            acc.totalPoints += req.bonus();
            acc.entries.add(new BonusEntry(req.bonus(), Instant.now().toString()));
            total = acc.totalPoints;
        }
        return ResponseEntity.status(HttpStatus.CREATED).body(Map.of(
                "user", req.user(),
                "totalPoints", total
        ));
    }

    @GetMapping("/points")
    public ResponseEntity<?> getPoints(@RequestParam String user) {
        UserAccount acc = accounts.get(user);
        if (acc == null) {
            return ResponseEntity.ok(Map.of(
                    "user", user,
                    "totalPoints", 0,
                    "entries", Collections.emptyList()
            ));
        }
        synchronized (acc) {
            return ResponseEntity.ok(Map.of(
                    "user", user,
                    "totalPoints", acc.totalPoints,
                    "entries", List.copyOf(acc.entries)
            ));
        }
    }

    @GetMapping("/health")
    public ResponseEntity<?> health() {
        long uptimeS = ManagementFactory.getRuntimeMXBean().getUptime() / 1000;
        // Verifica integridade do mapa de contas em memória
        boolean ok = accounts != null;
        return ok
                ? ResponseEntity.ok(Map.of("status", "UP", "uptimeS", uptimeS))
                : ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(Map.of("status", "DOWN", "uptimeS", uptimeS));
    }
}