package br.ufrn.imd.imdtravel;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.util.Map;

@RestController
public class TravelController {

    private final TravelService travelService;

    public TravelController(TravelService travelService) {
        this.travelService = travelService;
    }

    public record BuyTicketRequest(String flight, String day, String user) {}

    @PostMapping("/buyTicket")
    public ResponseEntity<?> buyTicket(@RequestBody BuyTicketRequest req, HttpServletRequest request) throws IOException {
        if (req == null
                || req.flight() == null || req.flight().isBlank()
                || req.day() == null || req.day().isBlank()
                || req.user() == null || req.user().isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("error", "invalid-request"));
        }
        String cid = String.valueOf(request.getAttribute("cid"));
        var receipt = travelService.buyTicket(req.flight(), req.day(), req.user(), cid);
        return ResponseEntity.status(HttpStatus.CREATED).body(receipt);
    }

    @GetMapping("/sales")
    public ResponseEntity<?> getSales() throws IOException {
        return ResponseEntity.ok(travelService.listSales());
    }

    @GetMapping("/health")
    public ResponseEntity<?> health() {
        long uptimeS = ManagementFactory.getRuntimeMXBean().getUptime() / 1000;
        if (!travelService.isHealthy()) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(Map.of("status", "down", "uptimeS", uptimeS));
        }
        return ResponseEntity.ok(Map.of("status", "ok", "uptimeS", uptimeS));
    }

    // Expõe estado interno dos Circuit Breakers, caches e fila de bônus pendentes
    @GetMapping("/status")
    public ResponseEntity<?> status() {
        return ResponseEntity.ok(travelService.getStatus());
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<?> handleMalformedJson(HttpMessageNotReadableException ex) {
        return ResponseEntity.badRequest().body(Map.of("error", "invalid-request"));
    }

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<?> handleStatusException(ResponseStatusException ex) {
        String reason = ex.getReason() != null ? ex.getReason() : "error";
        return ResponseEntity.status(ex.getStatusCode()).body(Map.of("error", reason));
    }
}