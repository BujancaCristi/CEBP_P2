package ro.upt.exchange.s2.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import ro.upt.exchange.s2.config.InsightsProperties;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Nightly market report agent. Spring AI {@link ChatClient} + the MCP server's tools (read-only + send_report).
 * Safeguards: at most {@code insights.agent.max-tool-calls} tool calls per run (enforced in code), nothing is
 * stored, and a failed run sends a short "report failed" email through {@code send_report}.
 *
 * <p>If the model writes the report but never calls {@code send_report} (some models stop early, or the
 * budget runs out first), the agent sends the returned report itself, with the recommendations the model
 * did propose, so "Run report now" always ends with an email.
 */
@Service
public class ReportAgent {

    private static final Logger log = LoggerFactory.getLogger(ReportAgent.class);

    static final String SEND_REPORT = "send_report";
    static final String PROPOSE = "propose_bot_config_change";

    public record ReportResult(LocalDate date, boolean sent, String report, int toolCalls, Instant generatedAt, String error) {}

    static final String SYSTEM_PROMPT = """
            You are the night-shift analyst of a stock exchange. Write the report for %1$s.
            1. Call these tools with exactly these arguments (always pass every argument shown):
               - get_market_summary  {"date": "%1$s"}
               - get_incidents       {"since": "%1$sT00:00:00Z"}
               - get_bot_performance {"date": "%1$s"}
               - get_bot_configs     {}
            2. Find: stocks that moved more than 5%%, incident types that appeared more than 10 times,
               stocks where the market maker lost money (pnl < 0 in get_bot_performance) or ended above 80%%
               of max inventory (inventoryPctOfMax > 80).
            3. Recommend changes only with propose_bot_config_change (configId comes from get_bot_configs),
               and only by these rules:
               - bot lost money on a stock that moved more than 5%%  -> spreadBps x 1.5
               - inventory above 80%% of max                         -> quoteQty x 0.5
               - more than 3 BOT_INVENTORY_LIMIT incidents           -> enabled = false
            4. Finish by calling send_report exactly once, with a short title, a markdown summary
               (overview, per-stock findings, incidents) and all recommendations returned by
               propose_bot_config_change.
            After send_report, answer with the same markdown report and nothing else.
            You may call at most %2$d tools in total. Tool names may carry a prefix
            (e.g. ..._get_market_summary); use the tool whose name ends with the name given here.
            """;

    private final ChatClient.Builder chatClientBuilder;
    private final ObjectProvider<ToolCallbackProvider> toolProviders;
    private final InsightsProperties props;
    private final ObjectMapper mapper;

    public ReportAgent(ChatClient.Builder chatClientBuilder, ObjectProvider<ToolCallbackProvider> toolProviders,
                       InsightsProperties props, ObjectMapper mapper) {
        this.chatClientBuilder = chatClientBuilder;
        this.toolProviders = toolProviders;
        this.props = props;
        this.mapper = mapper;
    }

    @Scheduled(cron = "${insights.agent.cron}", zone = "${insights.zone}")
    public void nightly() {
        run(LocalDate.now(props.zoneId()).minusDays(1));
    }

    public ReportResult run(LocalDate date) {
        int max = props.agent().maxToolCalls();
        AtomicInteger calls = new AtomicInteger();
        List<ToolCallback> tools = toolProviders.stream()
                .flatMap(p -> Arrays.stream(p.getToolCallbacks()))
                .map(t -> new CountingToolCallback(t, calls, max))
                .map(t -> (ToolCallback) t)
                .toList();
        if (tools.isEmpty()) {
            return failed(date, calls.get(), "no MCP tools available (is the MCP server reachable?)", null);
        }
        String report;
        try {
            report = chatClientBuilder.build().prompt()
                    .system(SYSTEM_PROMPT.formatted(date, max))
                    .user("Write the report for " + date + ".")
                    .toolCallbacks(tools)
                    .call()
                    .content();
        } catch (Exception e) {
            log.error("Report agent failed for {}", date, e);
            return failed(date, calls.get(), describe(e), tools);
        }
        if (CountingToolCallback.wasCalled(tools, SEND_REPORT)) {
            return new ReportResult(date, true, report, calls.get(), Instant.now(), null);
        }
        if (report == null || report.isBlank()) {
            return failed(date, calls.get(), "the model returned no report and did not call send_report", tools);
        }
        // The model wrote the report but did not send it: send it ourselves, with its recommendations.
        log.warn("Model did not call send_report for {}; sending the returned report directly", date);
        try {
            CountingToolCallback send = CountingToolCallback.find(tools, SEND_REPORT).orElseThrow(
                    () -> new IllegalStateException("the MCP server has no send_report tool"));
            send.callUncounted(sendReportInput("Market report for " + date, report, proposals(tools)));
            return new ReportResult(date, true, report, calls.get(), Instant.now(), null);
        } catch (Exception e) {
            log.error("Could not send the report for {}", date, e);
            return new ReportResult(date, false, report, calls.get(), Instant.now(), "sending the report failed: " + describe(e));
        }
    }

    private ReportResult failed(LocalDate date, int calls, String error, List<ToolCallback> tools) {
        if (tools != null) {
            CountingToolCallback.find(tools, SEND_REPORT).ifPresent(t -> {
                try {
                    t.callUncounted(sendReportInput("Report failed for " + date,
                            "The nightly report for " + date + " failed:\n\n> " + error, List.of()));
                } catch (Exception ex) {
                    log.warn("Could not send the 'report failed' email: {}", ex.getMessage());
                }
            });
        }
        return new ReportResult(date, false, null, calls, Instant.now(), error);
    }

    private String sendReportInput(String subject, String markdown, List<Map<String, Object>> recommendations) throws Exception {
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("subject", subject);
        input.put("markdown", markdown);
        input.put("recommendations", recommendations);
        return mapper.writeValueAsString(input);
    }

    /**
     * The recommendations the model obtained from propose_bot_config_change. An MCP tool result is a list of
     * content items whose {@code text} holds the tool's JSON; a plain JSON object is accepted too.
     */
    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> proposals(List<ToolCallback> tools) {
        List<Map<String, Object>> out = new ArrayList<>();
        CountingToolCallback.find(tools, PROPOSE).ifPresent(t -> {
            for (String result : t.results()) {
                try {
                    JsonNode node = mapper.readTree(result);
                    List<JsonNode> candidates = new ArrayList<>();
                    if (node.isArray()) {
                        for (JsonNode item : node) {
                            candidates.add(item.has("text") ? mapper.readTree(item.get("text").asText()) : item);
                        }
                    } else if (node.isTextual()) {
                        candidates.add(mapper.readTree(node.asText()));
                    } else {
                        candidates.add(node);
                    }
                    for (JsonNode c : candidates) {
                        if (c.isObject() && c.has("applyUrl")) out.add(mapper.convertValue(c, Map.class));
                    }
                } catch (Exception e) {
                    log.debug("Unreadable propose_bot_config_change result skipped: {}", e.getMessage());
                }
            }
        });
        return out;
    }

    private static String describe(Exception e) {
        Throwable root = e;
        while (root.getCause() != null && root.getCause() != root) root = root.getCause();
        String msg = root.getMessage() != null ? root.getMessage() : root.getClass().getSimpleName();
        return msg.length() > 500 ? msg.substring(0, 500) + "..." : msg;
    }
}
