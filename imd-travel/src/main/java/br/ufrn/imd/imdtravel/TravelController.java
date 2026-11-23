package br.ufrn.imd.imdtravel;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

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
        if (req.flight() == null || req.day() == null || req.user() == null) {
            return ResponseEntity.badRequest().body(Map.of("error", "missing-required-fields"));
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
                    .body(Map.of("status", "DOWN", "uptimeS", uptimeS));
        }
        return ResponseEntity.ok(Map.of("status", "UP", "uptimeS", uptimeS));
    }
}