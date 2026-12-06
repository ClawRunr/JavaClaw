package ai.javaclaw.tools;

import ai.javaclaw.agent.ToolApprovalOutcome;
import ai.javaclaw.agent.ToolApprovals;
import ai.javaclaw.agent.ToolGrants;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallConfirmationRequiredException;
import org.springframework.ai.model.tool.ToolCallDecision;
import org.springframework.ai.model.tool.ToolCallDecisions;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.model.tool.ToolExecutionResult;
import org.springframework.ai.session.advisor.SessionMemoryAdvisor;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * The main agent's tool-calling manager with tool approval applied, shared by its tool loop (the
 * plain one or tool search's) and the turn advisors that run the allowed calls of a resumed turn.
 * Each call of a reply is decided once, in this order:
 * <ol>
 *   <li>its tool is in the deny list ({@link ToolApprovalSettings}): refused without asking;</li>
 *   <li>the owner always denies its tool (a deny grant, {@link ToolGrants}): refused without asking;</li>
 *   <li>the owner always allows its tool (an allow grant): runs;</li>
 *   <li>its tool is in the allow list: runs;</li>
 *   <li>otherwise it waits for the owner's confirmation, or, when nobody can be asked
 *   ({@link ToolApprovals#CAN_ASK_TOOL_CONTEXT_KEY}), is not run.</li>
 * </ol>
 * A refused call never runs: the model gets {@link ToolApprovals#BLOCKED_BY_POLICY_MESSAGE}, or
 * {@link ToolApprovals#NO_ONE_TO_ASK_MESSAGE} when nobody could be asked, as its result. The calls
 * run with those decisions ({@link ToolCallDecisions}), and are logged from the same
 * verdicts once they ran (a batch that waits runs none).
 */
@Component
public final class PolicyToolCallingManager implements ToolCallingManager {

    /**
     * How a call is decided.
     *
     * @param denyMessage what the model is told about a refused call
     * @param outcome     what to log once it ran, or null when the policy has nothing to log
     */
    record Verdict(Kind kind, String denyMessage, ToolApprovalOutcome outcome) {

        enum Kind { DENY, ALLOW, ASK }
    }

    private final ToolCallingManager delegate = ToolCallingManagers.unlimited();
    private final ToolApprovalSettings settings;
    private final ToolGrants grants;
    private final ToolApprovals approvals;

    public PolicyToolCallingManager(ToolApprovalSettings settings, ToolGrants grants, ToolApprovals approvals) {
        this.settings = settings;
        this.grants = grants;
        this.approvals = approvals;
    }

    /** In order: deny list, deny grant, allow grant, allow list, ask. */
    Verdict verdict(AssistantMessage.ToolCall call) {
        String tool = call.name();
        if (settings.denies(tool)) {
            return new Verdict(Verdict.Kind.DENY, ToolApprovals.BLOCKED_BY_POLICY_MESSAGE, ToolApprovalOutcome.DENIED_BY_POLICY);
        }
        ToolGrants.Grant grant = grants.active(tool).orElse(null);
        if (grant != null) {
            return grant.effect() == ToolGrants.Effect.DENY
                    ? new Verdict(Verdict.Kind.DENY, ToolApprovals.BLOCKED_BY_POLICY_MESSAGE, ToolApprovalOutcome.DENIED_BY_GRANT)
                    : new Verdict(Verdict.Kind.ALLOW, null, ToolApprovalOutcome.ALLOWED_BY_GRANT);
        }
        return new Verdict(settings.allows(tool) ? Verdict.Kind.ALLOW : Verdict.Kind.ASK, null, null);
    }

    @Override
    public List<ToolDefinition> resolveToolDefinitions(ToolCallingChatOptions chatOptions) {
        return delegate.resolveToolDefinitions(chatOptions);
    }

    /**
     * Decides each call of the reply once. When the caller can ask and a call asks, the whole batch
     * waits for the owner; otherwise it runs, a call that would ask refused.
     */
    @Override
    public ToolExecutionResult executeToolCalls(Prompt prompt, ChatResponse chatResponse) {
        AssistantMessage reply = reply(chatResponse);
        List<String> keys = ToolCallDecisions.toolCallKeys(reply);
        List<Verdict> verdicts = verdicts(reply);
        boolean canAsk = canAsk(prompt);
        List<String> asking = new ArrayList<>();
        for (int i = 0; i < keys.size(); i++) {
            if (verdicts.get(i).kind() == Verdict.Kind.ASK) {
                asking.add(keys.get(i));
            }
        }
        if (canAsk && !asking.isEmpty()) {
            throw new ToolCallConfirmationRequiredException(asking);
        }
        List<ToolCallDecision> decisions = new ArrayList<>();
        List<ToolApprovalOutcome> outcomes = new ArrayList<>();
        for (int i = 0; i < keys.size(); i++) {
            Verdict verdict = verdicts.get(i);
            if (verdict.kind() == Verdict.Kind.ASK) {
                decisions.add(ToolCallDecision.deny(keys.get(i), ToolApprovals.NO_ONE_TO_ASK_MESSAGE));
                outcomes.add(ToolApprovalOutcome.NO_ONE_TO_ASK);
            } else {
                decisions.add(decision(keys.get(i), verdict));
                outcomes.add(verdict.outcome());
            }
        }
        ToolExecutionResult result = delegate.executeToolCalls(prompt, chatResponse, new ToolCallDecisions(decisions));
        log(prompt, reply, outcomes);
        return result;
    }

    /**
     * Decides each call of a resumed reply once: the owner's denial stands, then a refusal of the
     * policy, then the owner's decision on a call that asked, and otherwise the call runs. A call
     * the owner decided is logged already.
     */
    @Override
    public ToolExecutionResult executeToolCalls(Prompt prompt, ChatResponse chatResponse, ToolCallDecisions ownerDecisions) {
        AssistantMessage reply = reply(chatResponse);
        List<String> keys = ToolCallDecisions.toolCallKeys(reply);
        List<Verdict> verdicts = verdicts(reply);
        String sessionId = sessionId(prompt);
        List<ToolCallDecision> decisions = new ArrayList<>();
        List<ToolApprovalOutcome> outcomes = new ArrayList<>();
        for (int i = 0; i < keys.size(); i++) {
            String key = keys.get(i);
            Verdict verdict = verdicts.get(i);
            ToolCallDecision owner = ownerDecisions.decisionOn(key);
            boolean ownerDenied = owner != null && !owner.allowed();
            if (ownerDenied) {
                decisions.add(owner);
            } else if (verdict.kind() == Verdict.Kind.ASK) {
                decisions.add(Objects.requireNonNull(owner, () -> "No decision on tool call " + key));
            } else {
                decisions.add(decision(key, verdict));
            }
            outcomes.add(ownerDenied || approvals.decidedByOwner(sessionId, key) ? null : verdict.outcome());
        }
        ToolExecutionResult result = delegate.executeToolCalls(prompt, chatResponse, new ToolCallDecisions(decisions));
        log(prompt, reply, outcomes);
        return result;
    }

    private static ToolCallDecision decision(String key, Verdict verdict) {
        return verdict.kind() == Verdict.Kind.DENY ? ToolCallDecision.deny(key, verdict.denyMessage()) : ToolCallDecision.allow(key);
    }

    private List<Verdict> verdicts(AssistantMessage reply) {
        return reply.getToolCalls().stream().map(this::verdict).toList();
    }

    /** Logs each call of the reply that has an outcome, once the batch ran. */
    private void log(Prompt prompt, AssistantMessage reply, List<ToolApprovalOutcome> outcomes) {
        String sessionId = sessionId(prompt);
        List<String> keys = ToolCallDecisions.toolCallKeys(reply);
        for (int i = 0; i < keys.size(); i++) {
            if (outcomes.get(i) != null) {
                approvals.decidedByPolicy(sessionId, keys.get(i), reply.getToolCalls().get(i).name(), outcomes.get(i));
            }
        }
    }

    private static AssistantMessage reply(ChatResponse chatResponse) {
        return chatResponse.getResults().stream()
                .map(Generation::getOutput)
                .filter(AssistantMessage::hasToolCalls)
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("No tool call requested by the chat model"));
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
}
