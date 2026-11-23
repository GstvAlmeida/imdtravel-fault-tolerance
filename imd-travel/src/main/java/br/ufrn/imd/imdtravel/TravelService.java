package br.ufrn.imd.imdtravel;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class TravelService {

    private final RestClient airlinesClient;
    private final RestClient exchangeClient;
    private final RestClient fidelityClient;
    private final SalesRepository salesRepository;

    public TravelService(
            @Value("${services.airlines-hub}") String airlinesUrl,
            @Value("${services.exchange}") String exchangeUrl,
            @Value("${services.fidelity}") String fidelityUrl,
            SalesRepository salesRepository) {
        this.salesRepository = salesRepository;
        this.airlinesClient = RestClient.builder().baseUrl(airlinesUrl).build();
        this.exchangeClient = RestClient.builder().baseUrl(exchangeUrl).build();
        this.fidelityClient = RestClient.builder().baseUrl(fidelityUrl).build();
    }

    public Map<String, Object> buyTicket(String flight, String day, String user, String cid) throws IOException {
        Map<String, Object> flightInfo = fetchFlight(flight, day, cid);
        double valueUSD = ((Number) flightInfo.get("priceUSD")).doubleValue();

        Map<String, Object> exchangeInfo = fetchExchangeRate(cid);
        double rate = ((Number) exchangeInfo.get("rate")).doubleValue();
        String rateAsOf = String.valueOf(exchangeInfo.get("asOf"));

        double valueBRL = BigDecimal.valueOf(valueUSD * rate)
                .setScale(2, RoundingMode.HALF_UP)
                .doubleValue();

        Map<String, Object> sellResult = executeSell(flight, day, cid);
        String transactionId = String.valueOf(sellResult.get("transactionId"));

        int bonus = (int) valueUSD;
        creditBonus(user, bonus, cid);

        Map<String, Object> responseBody = new LinkedHashMap<>();
        responseBody.put("transactionId", transactionId);
        responseBody.put("flight", flight);
        responseBody.put("day", day);
        responseBody.put("user", user);
        responseBody.put("valueUSD", valueUSD);
        responseBody.put("valueBRL", valueBRL);
        responseBody.put("rate", rate);
        responseBody.put("rateAsOf", rateAsOf);
        responseBody.put("bonus", bonus);

        Map<String, Object> saleRecord = new LinkedHashMap<>();
        saleRecord.put("correlationId", cid);
        saleRecord.putAll(responseBody);
        saleRecord.put("timestamp", Instant.now().toString());

        salesRepository.appendSale(saleRecord);
        return responseBody;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> fetchFlight(String flight, String day, String cid) {
        try {
            return airlinesClient.get()
                    .uri(uriBuilder -> uriBuilder.path("/flight")
                            .queryParam("flight", flight)
                            .queryParam("day", day)
                            .build())
                    .header(CorrelationFilter.HEADER, cid)
                    .retrieve()
                    .body(Map.class);
        } catch (RuntimeException e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "airlineshub-failed", e);
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> fetchExchangeRate(String cid) {
        try {
            return exchangeClient.get()
                    .uri("/convert")
                    .header(CorrelationFilter.HEADER, cid)
                    .retrieve()
                    .body(Map.class);
        } catch (RuntimeException e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "exchange-failed", e);
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> executeSell(String flight, String day, String cid) {
        try {
            return airlinesClient.post()
                    .uri("/sell")
                    .header(CorrelationFilter.HEADER, cid)
                    .body(Map.of("flight", flight, "day", day))
                    .retrieve()
                    .body(Map.class);
        } catch (HttpClientErrorException.Conflict e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "sold-out", e);
        } catch (RuntimeException e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "airlineshub-failed", e);
        }
    }

    private void creditBonus(String user, int bonus, String cid) {
        try {
            fidelityClient.post()
                    .uri("/bonus")
                    .header(CorrelationFilter.HEADER, cid)
                    .body(Map.of("user", user, "bonus", bonus))
                    .retrieve()
                    .toBodilessEntity();
        } catch (RuntimeException e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "fidelity-failed", e);
        }
    }

    public List<Map<String, Object>> listSales() throws IOException {
        return salesRepository.findAll();
    }

    public boolean isHealthy() {
        return salesRepository.isStorageWritable();
    }
}