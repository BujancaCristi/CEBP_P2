package ro.upt.exchange.s2.agent;

import org.junit.jupiter.api.Test;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.DefaultToolDefinition;
import org.springframework.ai.tool.definition.ToolDefinition;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

class CountingToolCallbackTest {

    /** A tool named the way Spring AI's MCP client names it: client prefix + MCP tool name. */
    private static ToolCallback tool(String name) {
        return new ToolCallback() {
            @Override
            public ToolDefinition getToolDefinition() {
                return DefaultToolDefinition.builder().name(name).description(name).inputSchema("{}").build();
            }

            @Override
            public String call(String toolInput) {
                return "{\"ok\":true}";
            }
        };
    }

    @Test
    void findsPrefixedMcpToolsAndRecordsCalls() {
        AtomicInteger calls = new AtomicInteger();
        List<ToolCallback> tools = List.of(
                new CountingToolCallback(tool("spring_ai_mcp_client_mcp_server_get_market_summary"), calls, 15),
                new CountingToolCallback(tool("spring_ai_mcp_client_mcp_server_send_report"), calls, 15));

        assertThat(CountingToolCallback.find(tools, "send_report")).isPresent();
        assertThat(CountingToolCallback.find(tools, "get_incidents")).isEmpty();
        assertThat(CountingToolCallback.wasCalled(tools, "send_report")).isFalse();

        tools.get(1).call("{}");

        assertThat(CountingToolCallback.wasCalled(tools, "send_report")).isTrue();
        assertThat(CountingToolCallback.find(tools, "send_report").orElseThrow().results()).containsExactly("{\"ok\":true}");
    }

    @Test
    void budgetStopsTheModelButNotTheAgentsOwnFallback() {
        AtomicInteger calls = new AtomicInteger();
        CountingToolCallback send = new CountingToolCallback(tool("send_report"), calls, 1);

        assertThat(send.call("{}")).isEqualTo("{\"ok\":true}");
        assertThat(send.call("{}")).contains("budget of 1 exhausted");
        assertThat(send.callUncounted("{}")).isEqualTo("{\"ok\":true}");
    }
}
