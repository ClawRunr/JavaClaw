package ai.javaclaw.tools;

import ai.javaclaw.agent.ToolApprovals;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallDecisions;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.model.tool.ToolExecutionResult;
import org.springframework.ai.session.advisor.SessionMemoryAdvisor;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.ai.tool.metadata.ToolMetadata;

import java.util.List;

/**
 * The main agent's tool-calling manager with the {@link ToolApprovalSettings} applied: a tool in
 * the deny list is never asked about and never runs — its call gets
 * {@link ToolApprovals#BLOCKED_BY_POLICY_MESSAGE} as its result and is logged — a tool in the allow
 * list runs, and any other waits for the owner's confirmation.
 */
final class PolicyToolCallingManager implements ToolCallingManager {

    private final ToolCallingManager delegate;
    private final ToolApprovalSettings settings;
    private final ToolApprovals approvals;

    PolicyToolCallingManager(ToolApprovalSettings settings, ToolApprovals approvals) {
        this.settings = settings;
        this.approvals = approvals;
        this.delegate = ToolCallingManager.builder()
                .unlimitedCallsPerTool()
                .unlimitedTotalToolCalls()
                .toolCallConfirmationPolicy((toolCall, toolMetadata) -> settings.decide(toolCall.name()) == ToolApprovalSettings.Decision.ASK)
                .build();
    }

    @Override
    public List<ToolDefinition> resolveToolDefinitions(ToolCallingChatOptions chatOptions) {
        return delegate.resolveToolDefinitions(chatOptions);
    }

    @Override
    public ToolExecutionResult executeToolCalls(Prompt prompt, ChatResponse chatResponse) {
        ToolExecutionResult result = delegate.executeToolCalls(blocking(prompt), chatResponse);
        logBlocked(prompt, chatResponse);
        return result;
    }

    @Override
    public ToolExecutionResult executeToolCalls(Prompt prompt, ChatResponse chatResponse, ToolCallDecisions decisions) {
        ToolExecutionResult result = delegate.executeToolCalls(blocking(prompt), chatResponse, decisions);
        logBlocked(prompt, chatResponse);
        return result;
    }

    /** The prompt with every denied tool's callback replaced by one that refuses to run. */
    private Prompt blocking(Prompt prompt) {
        if (!(prompt.getOptions() instanceof ToolCallingChatOptions options) || options.getToolCallbacks() == null
                || options.getToolCallbacks().stream().noneMatch(this::denied)) {
            return prompt;
        }
        List<ToolCallback> callbacks = options.getToolCallbacks().stream()
                .map(callback -> denied(callback) ? new BlockedToolCallback(callback) : callback)
                .toList();
        ToolCallingChatOptions blocking = ((ToolCallingChatOptions.Builder<?>) options.mutate()).toolCallbacks(callbacks).build();
        return prompt.mutate().chatOptions(blocking).build();
    }

    private boolean denied(ToolCallback callback) {
        return settings.decide(callback.getToolDefinition().name()) == ToolApprovalSettings.Decision.DENY;
    }

    /** Logs each call of a denied tool, once the calls ran (a batch that waits runs none). */
    private void logBlocked(Prompt prompt, ChatResponse chatResponse) {
        String sessionId = sessionId(prompt);
        chatResponse.getResults().stream()
                .map(Generation::getOutput)
                .filter(AssistantMessage::hasToolCalls)
                .findFirst()
                .ifPresent(reply -> {
                    List<String> keys = ToolCallDecisions.toolCallKeys(reply);
                    for (int i = 0; i < keys.size(); i++) {
                        String name = reply.getToolCalls().get(i).name();
                        if (settings.decide(name) == ToolApprovalSettings.Decision.DENY) {
                            approvals.blockedByPolicy(sessionId, keys.get(i), name);
                        }
                    }
                });
    }

    /** The session, which the turn advisors put into the tool context. */
    private static String sessionId(Prompt prompt) {
        if (prompt.getOptions() instanceof ToolCallingChatOptions options && options.getToolContext() != null) {
            Object sessionId = options.getToolContext().get(SessionMemoryAdvisor.SESSION_ID_CONTEXT_KEY);
            if (sessionId != null) {
                return sessionId.toString();
            }
        }
        return "unknown";
    }

    /** A denied tool: the model sees it as before, but a call never runs it. */
    private record BlockedToolCallback(ToolCallback blocked) implements ToolCallback {

        @Override
        public ToolDefinition getToolDefinition() {
            return blocked.getToolDefinition();
        }

        @Override
        public ToolMetadata getToolMetadata() {
            return blocked.getToolMetadata();
        }

        @Override
        public String call(String toolInput) {
            return ToolApprovals.BLOCKED_BY_POLICY_MESSAGE;
        }

        @Override
        public String call(String toolInput, ToolContext toolContext) {
            return ToolApprovals.BLOCKED_BY_POLICY_MESSAGE;
        }
    }
}
