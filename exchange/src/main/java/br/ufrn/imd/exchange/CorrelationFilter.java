package br.ufrn.imd.exchange;

import tools.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

@Component
public class CorrelationFilter extends OncePerRequestFilter {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    public static final String HEADER = "X-Correlation-Id";

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException {
        long start = System.nanoTime();
        String cid = req.getHeader(HEADER);
        if (cid == null || cid.isBlank()) {
            cid = UUID.randomUUID().toString();
        }
        res.setHeader(HEADER, cid);

        try {
            chain.doFilter(req, res);
        } finally {
            long ms = (System.nanoTime() - start) / 1_000_000;
            try {
                Map<String, Object> log = new LinkedHashMap<>();
                log.put("ts", Instant.now().toString());
                log.put("svc", "exchange");
                log.put("cid", cid);
                log.put("event", "http_request");
                log.put("ms", ms);
                log.put("method", req.getMethod());
                log.put("path", req.getRequestURI());
                log.put("status", res.getStatus());
                System.out.println(MAPPER.writeValueAsString(log));
            } catch (Exception ignored) {
            }
        }
    }
}