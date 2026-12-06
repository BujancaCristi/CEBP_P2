package ro.upt.exchange.s2.agent;

import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Wraps an MCP tool so the run cannot exceed the tool-call budget, remembers whether it was called,
 * and keeps what it returned (the agent re-uses the recommendations if it has to send the report itself).
 */
final class CountingToolCallback implements ToolCallback {

    private final ToolCallback delegate;
    private final AtomicInteger counter;
    private final int max;
    private final List<String> results = new CopyOnWriteArrayList<>();
    private volatile boolean called;

    CountingToolCallback(ToolCallback delegate, AtomicInteger counter, int max) {
        this.delegate = delegate;
        this.counter = counter;
        this.max = max;
    }

    static boolean wasCalled(List<ToolCallback> tools, String name) {
        return find(tools, name).map(c -> c.called).orElse(false);
    }

    /**
     * Finds a tool by its MCP name. Spring AI's MCP client prefixes every tool with the client's name
     * (e.g. {@code spring_ai_mcp_client_mcp_server_send_report}), so the name is matched as a suffix.
     */
    static Optional<CountingToolCallback> find(List<ToolCallback> tools, String name) {
        return tools.stream()
                .filter(t -> t instanceof CountingToolCallback c && isTool(c.getToolDefinition().name(), name))
                .map(t -> (CountingToolCallback) t)
                .findFirst();
    }

    static boolean isTool(String fullName, String name) {
        return fullName.equals(name) || fullName.endsWith("_" + name);
    }

    /** What the tool returned to the model, in call order. */
    List<String> results() {
        return results;
    }

    /** Calls the tool outside the model's budget: for the agent's own fallback emails, not for the model. */
    String callUncounted(String toolInput) {
        String result = delegate.call(toolInput);
        called = true;
        results.add(result);
        return result;
    }

    @Override
    public ToolDefinition getToolDefinition() {
        return delegate.getToolDefinition();
    }

    @Override
    public String call(String toolInput) {
        return call(toolInput, null);
    }

    @Override
    public String call(String toolInput, ToolContext toolContext) {
        if (counter.getAndUpdate(v -> v < max ? v + 1 : v) >= max) {
            return "{\"error\":\"tool call budget of " + max + " exhausted; finish the report now\"}";
        }
        String result = toolContext == null ? delegate.call(toolInput) : delegate.call(toolInput, toolContext);
        called = true;
        results.add(result);
        return result;
    }
}
