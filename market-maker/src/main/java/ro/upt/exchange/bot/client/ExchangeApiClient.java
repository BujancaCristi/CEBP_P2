package ro.upt.exchange.bot.client;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import ro.upt.exchange.bot.config.BotProperties;

import java.math.BigDecimal;
import java.util.*;
import java.util.function.Function;

/**
 * REST Client for S1 Exchange Core.
 * Handles authentication, fetching configs, querying books, and placing/canceling orders.
 */
@Component
public class ExchangeApiClient {

    private static final Logger log = LoggerFactory.getLogger(ExchangeApiClient.class);

    private final RestClient restClient;
    private final BotProperties props;
    private final ObjectMapper objectMapper;
    private volatile String authToken;

    public ExchangeApiClient(BotProperties props, ObjectMapper objectMapper) {
        this.props = props;
        this.objectMapper = objectMapper;
        this.restClient = RestClient.builder()
                .baseUrl(props.s1Url())
                .defaultHeader(HttpHeaders.ACCEPT, MediaType.APPLICATION_JSON_VALUE)
                .build();
    }

    public synchronized boolean login() {
        log.info("Attempting login to S1 at {} as '{}'", props.s1Url(), props.username());
        try {
            Map<String, String> body = Map.of(
                    "username", props.username(),
                    "password", props.password()
            );

            String response = restClient.post()
                    .uri("/api/auth/login")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(String.class);

            JsonNode root = objectMapper.readTree(response);
            if (root.has("token")) {
                this.authToken = root.get("token").asText();
                log.info("Successfully authenticated with S1");
                return true;
            } else {
                log.error("Login response did not contain token: {}", response);
                return false;
            }
        } catch (Exception e) {
            log.error("Login failed: {}", e.getMessage());
            return false;
        }
    }

    public String getAuthToken() {
        return authToken;
    }

    public List<Map<String, Object>> getMyConfigs() {
        try {
            String json = withToken(token -> restClient.get()
                    .uri("/api/bots/me/configs")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                    .retrieve()
                    .body(String.class));

            return objectMapper.readValue(json, new TypeReference<>() {});
        } catch (Exception e) {
            log.error("Failed to fetch bot configs: {}", e.getMessage());
            return Collections.emptyList();
        }
    }

    public Map<String, Object> getStock(String symbol) {
        try {
            String json = withToken(token -> restClient.get()
                    .uri("/api/stocks/" + symbol)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                    .retrieve()
                    .body(String.class));

            return objectMapper.readValue(json, new TypeReference<>() {});
        } catch (Exception e) {
            log.error("Failed to fetch stock {}: {}", symbol, e.getMessage());
            return Collections.emptyMap();
        }
    }

    public Map<String, Object> getBook(String symbol) {
        try {
            String json = withToken(token -> restClient.get()
                    .uri("/api/stocks/" + symbol + "/book")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                    .retrieve()
                    .body(String.class));

            return objectMapper.readValue(json, new TypeReference<>() {});
        } catch (Exception e) {
            log.error("Failed to fetch order book for {}: {}", symbol, e.getMessage());
            return Collections.emptyMap();
        }
    }

    public List<Map<String, Object>> getPortfolio() {
        try {
            String json = withToken(token -> restClient.get()
                    .uri("/api/portfolio")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                    .retrieve()
                    .body(String.class));

            return objectMapper.readValue(json, new TypeReference<>() {});
        } catch (Exception e) {
            log.error("Failed to fetch portfolio: {}", e.getMessage());
            return Collections.emptyList();
        }
    }

    public Long placeLimitOrder(String symbol, String side, BigDecimal price, long qty) {
        try {
            Map<String, Object> orderReq = new LinkedHashMap<>();
            orderReq.put("symbol", symbol);
            orderReq.put("side", side);
            orderReq.put("type", "LIMIT");
            orderReq.put("price", price);
            orderReq.put("qty", qty);

            String response = withToken(token -> restClient.post()
                    .uri("/api/orders")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(orderReq)
                    .retrieve()
                    .body(String.class));

            JsonNode root = objectMapper.readTree(response);
            if (root.has("id")) {
                long orderId = root.get("id").asLong();
                log.debug("Placed {} order #{} for {} {} @ {}", side, orderId, qty, symbol, price);
                return orderId;
            }
        } catch (Exception e) {
            log.warn("Failed to place {} order for {} @ {}: {}", side, symbol, price, e.getMessage());
        }
        return null;
    }

    public boolean cancelOrder(long orderId) {
        try {
            withToken(token -> {
                restClient.delete()
                    .uri("/api/orders/" + orderId)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                    .retrieve()
                    .toBodilessEntity();
                return null;
            });
            log.debug("Cancelled order #{}", orderId);
            return true;
        } catch (Exception e) {
            log.warn("Failed to cancel order #{}: {}", orderId, e.getMessage());
            return false;
        }
    }

    /**
     * Runs one authenticated call. S1's JWTs expire after 12 hours; on a 401 the bot logs in again and retries
     * once, so it keeps quoting through the night instead of failing every call after expiry.
     */
    private <T> T withToken(Function<String, T> call) {
        ensureAuthenticated();
        try {
            return call.apply(authToken);
        } catch (HttpClientErrorException.Unauthorized e) {
            log.warn("S1 rejected the bot's token (expired?); logging in again");
            authToken = null;
            ensureAuthenticated();
            return call.apply(authToken);
        }
    }

    private void ensureAuthenticated() {
        if (authToken == null) {
            if (!login()) {
                throw new IllegalStateException("Not authenticated with S1 Exchange Core");
            }
        }
    }
}
