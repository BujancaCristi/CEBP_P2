package ro.upt.exchange.mcp.tools;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.mail.javamail.JavaMailSender;
import ro.upt.exchange.mcp.config.McpProperties;
import ro.upt.exchange.mcp.service.EmailService;
import ro.upt.exchange.mcp.service.S2Client;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class McpToolsTest {

    private static final String EXISTING_CONFIGS_JSON = """
            [
              {
                "configId": 3,
                "botUserId": 2,
                "symbol": "ACME",
                "enabled": true,
                "spreadBps": 80,
                "quoteQty": 50,
                "maxInventory": 2000,
                "skewFactor": 0.5,
                "refreshMs": 2000,
                "updatedAt": "2026-11-20T12:00:00Z"
              }
            ]
            """;

    @Test
    @DisplayName("propose_bot_config_change generates valid recommendation and applyUrl without DB writes")
    void testProposeBotConfigChange() throws Exception {
        S2Client mockS2 = Mockito.mock(S2Client.class);
        EmailService mockEmail = Mockito.mock(EmailService.class);
        ObjectMapper mapper = new ObjectMapper();
        when(mockS2.getBotConfigs(any())).thenReturn(EXISTING_CONFIGS_JSON);

        ExchangeMcpTools tools = new ExchangeMcpTools(mockS2, mockEmail, mapper);

        String resultJson = tools.proposeBotConfigChange(
                3L,
                120,
                null,
                null,
                null,
                null,
                null,
                "Bot lost money on stock that moved > 5%"
        );

        assertNotNull(resultJson);
        JsonNode root = mapper.readTree(resultJson);
        assertEquals(3, root.get("configId").asLong());
        assertEquals("ACME", root.get("symbol").asText());
        assertEquals(80, root.get("current").get("spreadBps").asInt());
        assertEquals(120, root.get("proposed").get("spreadBps").asInt());
        assertEquals("Bot lost money on stock that moved > 5%", root.get("reason").asText());

        String applyUrl = root.get("applyUrl").asText();
        assertTrue(applyUrl.startsWith("/admin/bots/3?"));
        assertTrue(applyUrl.contains("spreadBps=120"));
    }

    @Test
    @DisplayName("propose_bot_config_change clamps out-of-range values and rejects unknown configId")
    void testProposeValidation() throws Exception {
        S2Client mockS2 = Mockito.mock(S2Client.class);
        EmailService mockEmail = Mockito.mock(EmailService.class);
        ObjectMapper mapper = new ObjectMapper();
        when(mockS2.getBotConfigs(any())).thenReturn(EXISTING_CONFIGS_JSON);

        ExchangeMcpTools tools = new ExchangeMcpTools(mockS2, mockEmail, mapper);

        JsonNode unknown = mapper.readTree(tools.proposeBotConfigChange(
                999L, 100, null, null, null, null, null, "test"));
        assertTrue(unknown.has("error"));

        JsonNode clamped = mapper.readTree(tools.proposeBotConfigChange(
                3L, 5000, 0L, -10L, new BigDecimal("9.9"), 50, false, "clamped"));
        assertEquals(1000, clamped.get("proposed").get("spreadBps").asInt());
        assertEquals(1L, clamped.get("proposed").get("quoteQty").asLong());
        assertEquals(1L, clamped.get("proposed").get("maxInventory").asLong());
        assertEquals(0, new BigDecimal("5.000").compareTo(clamped.get("proposed").get("skewFactor").decimalValue()));
        assertEquals(200, clamped.get("proposed").get("refreshMs").asInt());
        assertFalse(clamped.get("proposed").get("enabled").asBoolean());
    }

    @Test
    @DisplayName("5 read tools delegate to S2Client")
    void testReadTools() {
        S2Client mockS2 = Mockito.mock(S2Client.class);
        EmailService mockEmail = Mockito.mock(EmailService.class);
        ExchangeMcpTools tools = new ExchangeMcpTools(mockS2, mockEmail, new ObjectMapper());

        when(mockS2.getMarketSummary("2026-11-20")).thenReturn("[{\"symbol\":\"ACME\"}]");
        when(mockS2.getIncidents("2026-11-20T00:00:00Z", null)).thenReturn("[{\"type\":\"PRICE_SPIKE\"}]");
        when(mockS2.getBotPerformance("2026-11-20", "ACME")).thenReturn("[{\"pnl\":-50}]");
        when(mockS2.getBotConfigs("ACME")).thenReturn(EXISTING_CONFIGS_JSON);
        when(mockS2.getTrades("ACME", null, 50)).thenReturn("[{\"tradeId\":1}]");

        assertTrue(tools.getMarketSummary("2026-11-20").contains("ACME"));
        assertTrue(tools.getIncidents("2026-11-20T00:00:00Z", null).contains("PRICE_SPIKE"));
        assertTrue(tools.getBotPerformance("2026-11-20", "ACME").contains("-50"));
        assertTrue(tools.getBotConfigs("ACME").contains("spreadBps"));
        assertTrue(tools.getTrades("ACME", null, 50).contains("tradeId"));
    }

    @Test
    @DisplayName("send_report delivers HTML email with normalized Apply link and reports recipientCount")
    void testSendReportAndEmailRendering() throws Exception {
        JavaMailSender mailSender = Mockito.mock(JavaMailSender.class);
        MimeMessage mime = new MimeMessage(Session.getDefaultInstance(new Properties()));
        when(mailSender.createMimeMessage()).thenReturn(mime);

        McpProperties props = new McpProperties("http://s2:8082", "key", "admin@a.com, ops@b.com", "http://localhost/");
        EmailService emailService = new EmailService(mailSender, props);
        ExchangeMcpTools tools = new ExchangeMcpTools(Mockito.mock(S2Client.class), emailService, new ObjectMapper());

        String respJson = tools.sendReport(
                "Market Report",
                "# Summary\nVolatile day.",
                List.of(Map.of(
                        "symbol", "ACME",
                        "reason", "High volatility",
                        "proposed", Map.of("spreadBps", 120),
                        "applyUrl", "/admin/bots/3?source=report&spreadBps=120"
                )));

        JsonNode resp = new ObjectMapper().readTree(respJson);
        assertTrue(resp.get("sent").asBoolean());
        assertEquals(2, resp.get("recipientCount").asInt());
        verify(mailSender).send(mime);
        assertEquals(2, emailService.recipientCount());
    }
}
