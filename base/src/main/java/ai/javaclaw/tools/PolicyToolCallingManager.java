package ai.javaclaw.tools;

import ai.javaclaw.agent.ToolApprovalOutcome;
import ai.javaclaw.agent.ToolApprovals;
import ai.javaclaw.agent.ToolGrants;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallDecision;
import org.springframework.ai.model.tool.ToolCallDecisions;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.model.tool.ToolExecutionResult;
import org.springframework.ai.session.advisor.SessionMemoryAdvisor;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.ai.tool.metadata.ToolMetadata;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * The main agent's tool-calling manager with tool approval applied, shared by its tool loop (the
 * plain one or tool search's) and the turn advisors that run the allowed calls of a resumed turn. A call of a tool is decided in
 * this order:
 * <ol>
 *   <li>the tool is in the deny list ({@link ToolApprovalSettings}): refused without asking;</li>
 *   <li>the owner always denies it (a deny grant, {@link ToolGrants}): refused without asking;</li>
 *   <li>the owner always allows it (an allow grant): runs;</li>
 *   <li>the tool is in the allow list: runs;</li>
 *   <li>otherwise it waits for the owner's confirmation, or, when nobody can be asked
 *   ({@link ToolApprovals#CAN_ASK_TOOL_CONTEXT_KEY}), is not run.</li>
 * </ol>
 * A refused call never runs: it gets {@link ToolApprovals#BLOCKED_BY_POLICY_MESSAGE} as its
 * result, or {@link ToolApprovals#NO_ONE_TO_ASK_MESSAGE} when nobody could be asked. A refused call and one decided by a grant are logged once they ran (a batch that waits
 * runs none).
 */
@Component
public final class PolicyToolCallingManager implements ToolCallingManager {

    /** How a call of a tool is decided, and whether a grant decides it. */
    record Verdict(Kind kind, boolean byGrant) {

        enum Kind { DENY, ALLOW, ASK }
    }

    private final ToolCallingManager delegate;
    /** For a request that cannot ask: it never waits, since every call that would ask is refused. */
    private final ToolCallingManager neverAsking;
    private final ToolApprovalSettings settings;
    private final ToolGrants grants;
    private final ToolApprovals approvals;

    public PolicyToolCallingManager(ToolApprovalSettings settings, ToolGrants grants, ToolApprovals approvals) {
        this.settings = settings;
        this.grants = grants;
        this.approvals = approvals;
        this.delegate = ToolCallingManager.builder()
                .unlimitedCallsPerTool()
                .unlimitedTotalToolCalls()
                .toolCallConfirmationPolicy((toolCall, toolMetadata) -> verdict(toolCall.name()).kind() == Verdict.Kind.ASK)
                .build();
        this.neverAsking = ToolCallingManager.builder()
                .unlimitedCallsPerTool()
                .unlimitedTotalToolCalls()
                .build();
    }

    /** In order: deny list, deny grant, allow grant, allow list, ask. */
    Verdict verdict(String tool) {
        if (settings.denies(tool)) {
            return new Verdict(Verdict.Kind.DENY, false);
        }
        ToolGrants.Grant grant = grants.active(tool).orElse(null);
        if (grant != null) {
            return new Verdict(grant.effect() == ToolGrants.Effect.DENY ? Verdict.Kind.DENY : Verdict.Kind.ALLOW, true);
        }
        return new Verdict(settings.allows(tool) ? Verdict.Kind.ALLOW : Verdict.Kind.ASK, false);
    }

    @Override
    public List<ToolDefinition> resolveToolDefinitions(ToolCallingChatOptions chatOptions) {
        return delegate.resolveToolDefinitions(chatOptions);
    }

    @Override
    public ToolExecutionResult executeToolCalls(Prompt prompt, ChatResponse chatResponse) {
        boolean canAsk = canAsk(prompt);
        ToolExecutionResult result = (canAsk ? delegate : neverAsking).executeToolCalls(blocking(prompt, canAsk), chatResponse);
        logDecidedByPolicy(prompt, chatResponse, null, canAsk);
        return result;
    }

    @Override
    public ToolExecutionResult executeToolCalls(Prompt prompt, ChatResponse chatResponse, ToolCallDecisions decisions) {
        boolean canAsk = canAsk(prompt);
        ToolExecutionResult result = delegate.executeToolCalls(blocking(prompt, canAsk), chatResponse, decisions);
        logDecidedByPolicy(prompt, chatResponse, decisions, canAsk);
        return result;
    }

    /** The prompt with every refused tool's callback replaced by one that refuses to run. */
    private Prompt blocking(Prompt prompt, boolean canAsk) {
        if (!(prompt.getOptions() instanceof ToolCallingChatOptions options) || options.getToolCallbacks() == null
                || options.getToolCallbacks().stream().allMatch(callback -> refusal(callback, canAsk) == null)) {
            return prompt;
        }
        List<ToolCallback> callbacks = options.getToolCallbacks().stream()
                .map(callback -> {
                    String refusal = refusal(callback, canAsk);
                    return refusal == null ? callback : new RefusedToolCallback(callback, refusal);
                })
                .toList();
        ToolCallingChatOptions blocking = ((ToolCallingChatOptions.Builder<?>) options.mutate()).toolCallbacks(callbacks).build();
        return prompt.mutate().chatOptions(blocking).build();
    }

    /** What the model is told instead of the tool's result, or {@code null} when the tool may run. */
    private String refusal(ToolCallback callback, boolean canAsk) {
        return switch (verdict(callback.getToolDefinition().name()).kind()) {
            case DENY -> ToolApprovals.BLOCKED_BY_POLICY_MESSAGE;
            case ASK -> canAsk ? null : ToolApprovals.NO_ONE_TO_ASK_MESSAGE;
            case ALLOW -> null;
        };
    }

    /**
     * Logs each call that ran as the policy decided it: refused, not run because nobody can be
     * asked, or decided by a grant. A call of a resumed turn that the owner decided, or that its
     * decisions deny, is not the policy's.
     */
    private void logDecidedByPolicy(Prompt prompt, ChatResponse chatResponse, ToolCallDecisions decisions, boolean canAsk) {
        String sessionId = sessionId(prompt);
        chatResponse.getResults().stream()
                .map(Generation::getOutput)
                .filter(AssistantMessage::hasToolCalls)
                .findFirst()
                .ifPresent(reply -> {
                    List<String> keys = ToolCallDecisions.toolCallKeys(reply);
                    for (int i = 0; i < keys.size(); i++) {
                        String key = keys.get(i);
                        if (decisions != null) {
                            ToolCallDecision decision = decisions.decisionOn(key);
                            if (decision == null || !decision.allowed() || approvals.decidedByOwner(sessionId, key)) {
                                continue;
                            }
                        }
                        logDecidedByPolicy(sessionId, key, reply.getToolCalls().get(i).name(), canAsk);
                    }
                });
    }

    private void logDecidedByPolicy(String sessionId, String key, String tool, boolean canAsk) {
        Verdict verdict = verdict(tool);
        if (verdict.byGrant()) {
            approvals.decidedByPolicy(sessionId, key, tool, verdict.kind() == Verdict.Kind.DENY
                    ? ToolApprovalOutcome.DENIED_BY_GRANT : ToolApprovalOutcome.ALLOWED_BY_GRANT);
        } else if (verdict.kind() == Verdict.Kind.DENY) {
            approvals.decidedByPolicy(sessionId, key, tool, ToolApprovalOutcome.DENIED_BY_POLICY);
        } else if (verdict.kind() == Verdict.Kind.ASK && !canAsk) {
            approvals.decidedByPolicy(sessionId, key, tool, ToolApprovalOutcome.NO_ONE_TO_ASK);
        }
    }

    /** Whether the caller can ask the owner, as {@code DefaultAgent} puts it into the tool context. */
    private static boolean canAsk(Prompt prompt) {
        return prompt.getOptions() instanceof ToolCallingChatOptions options && options.getToolContext() != null
                && Boolean.TRUE.equals(options.getToolContext().get(ToolApprovals.CAN_ASK_TOOL_CONTEXT_KEY));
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

    /** A refused tool: the model sees it as before, but a call never runs it and gets the message. */
    private record RefusedToolCallback(ToolCallback refused, String message) implements ToolCallback {

        @Override
        public ToolDefinition getToolDefinition() {
            return refused.getToolDefinition();
        }

        @Override
        public ToolMetadata getToolMetadata() {
            return refused.getToolMetadata();
        }

        @Override
        public String call(String toolInput) {
            return message;
        }

        @Override
        public String call(String toolInput, ToolContext toolContext) {
            return message;
        }
    }
}
