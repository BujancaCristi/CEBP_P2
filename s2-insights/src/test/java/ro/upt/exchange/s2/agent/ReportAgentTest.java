package ro.upt.exchange.s2.agent;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.ai.tool.definition.DefaultToolDefinition;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.beans.factory.ObjectProvider;
import ro.upt.exchange.s2.config.InsightsProperties;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ReportAgentTest {

    private static final InsightsProperties PROPS = new InsightsProperties(
            "secret-secret-secret-secret-secret-secret",
            "api-key",
            List.of("exchange.trades"),
            "Europe/Bucharest",
            new InsightsProperties.Agent(15, "0 0 2 * * *"));

    private static ToolCallback stubTool(String name, List<String> receivedInputs, String response) {
        return new ToolCallback() {
            @Override
            public ToolDefinition getToolDefinition() {
                return DefaultToolDefinition.builder().name(name).description(name).inputSchema("{}").build();
            }

            @Override
            public String call(String toolInput) {
                receivedInputs.add(toolInput);
                return response;
            }
        };
    }

    @SuppressWarnings("unchecked")
    private static ObjectProvider<ToolCallbackProvider> providerOf(ToolCallback... callbacks) {
        ObjectProvider<ToolCallbackProvider> provider = mock(ObjectProvider.class);
        ToolCallbackProvider tcp = () -> callbacks;
        when(provider.stream()).thenAnswer(inv -> callbacks.length == 0 ? Stream.empty() : Stream.of(tcp));
        return provider;
    }

    private static ChatClient.Builder mockChatBuilder(String content, RuntimeException failure) {
        ChatClient.Builder builder = mock(ChatClient.Builder.class);
        ChatClient client = mock(ChatClient.class);
        ChatClient.ChatClientRequestSpec request = mock(ChatClient.ChatClientRequestSpec.class);
        ChatClient.CallResponseSpec response = mock(ChatClient.CallResponseSpec.class);

        when(builder.build()).thenReturn(client);
        when(client.prompt()).thenReturn(request);
        when(request.system(anyString())).thenReturn(request);
        when(request.user(anyString())).thenReturn(request);
        when(request.toolCallbacks(anyList())).thenReturn(request);
        when(request.call()).thenReturn(response);
        if (failure != null) {
            when(response.content()).thenThrow(failure);
        } else {
            when(response.content()).thenReturn(content);
        }
        return builder;
    }

    @Test
    void returnsFailureWhenNoMcpToolsAvailable() {
        ReportAgent agent = new ReportAgent(mockChatBuilder("", null), providerOf(), PROPS, new ObjectMapper());
        ReportAgent.ReportResult result = agent.run(LocalDate.of(2026, 11, 16));

        assertThat(result.sent()).isFalse();
        assertThat(result.error()).contains("no MCP tools available");
    }

    @Test
    void fallbackSendsReportWhenModelSkipsSendReportTool() {
        List<String> sentPayloads = new ArrayList<>();
        ToolCallback sendTool = stubTool("mcp_send_report", sentPayloads, "{\"sent\":true}");
        ReportAgent agent = new ReportAgent(
                mockChatBuilder("# Market Report\nAll clear.", null),
                providerOf(sendTool), PROPS, new ObjectMapper());

        ReportAgent.ReportResult result = agent.run(LocalDate.of(2026, 11, 16));

        assertThat(result.sent()).isTrue();
        assertThat(result.error()).isNull();
        assertThat(result.report()).contains("Market Report");
        assertThat(sentPayloads).hasSize(1);
        assertThat(sentPayloads.getFirst()).contains("Market report for 2026-11-16");
    }

    @Test
    void sendsFailureEmailWhenModelThrows() {
        List<String> sentPayloads = new ArrayList<>();
        ToolCallback sendTool = stubTool("send_report", sentPayloads, "{\"sent\":true}");
        ReportAgent agent = new ReportAgent(
                mockChatBuilder(null, new RuntimeException("HTTP 429 rate limited")),
                providerOf(sendTool), PROPS, new ObjectMapper());

        ReportAgent.ReportResult result = agent.run(LocalDate.of(2026, 11, 16));

        assertThat(result.sent()).isFalse();
        assertThat(result.error()).contains("HTTP 429 rate limited");
        assertThat(sentPayloads).hasSize(1);
        assertThat(sentPayloads.getFirst()).contains("Report failed for 2026-11-16");
    }
}
