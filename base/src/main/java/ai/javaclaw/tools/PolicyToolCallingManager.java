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
        List<String> asking = new ArrayList<>();
        for (int i = 0; i < keys.size(); i++) {
            if (verdicts.get(i).kind() == Verdict.Kind.ASK) {
                asking.add(keys.get(i));
            }
        }
        if (canAsk(prompt) && !asking.isEmpty()) {
            throw new ToolCallConfirmationRequiredException(asking);
        }
        return run(prompt, chatResponse, verdicts, null);
    }

    /** Decides each call of a resumed reply once, with the owner's decisions on the calls that asked. */
    @Override
    public ToolExecutionResult executeToolCalls(Prompt prompt, ChatResponse chatResponse, ToolCallDecisions ownerDecisions) {
        return run(prompt, chatResponse, verdicts(reply(chatResponse)), ownerDecisions);
    }

    /**
     * Runs the reply's calls, each decided once: the owner's denial stands, then a refusal of the
     * policy, then the policy's allowance, and a call that asks gets the owner's decision or, in a
     * new batch, is refused because nobody can be asked. Logs the policy's outcomes once they ran;
     * a call the owner decided is logged already.
     *
     * @param verdicts       the calls' verdicts, in order
     * @param ownerDecisions the owner's decisions when the reply resumes, null for a new batch
     */
    private ToolExecutionResult run(Prompt prompt, ChatResponse chatResponse, List<Verdict> verdicts,
                                    ToolCallDecisions ownerDecisions) {
        AssistantMessage reply = reply(chatResponse);
        List<String> keys = ToolCallDecisions.toolCallKeys(reply);
        String sessionId = sessionId(prompt);
        List<ToolCallDecision> decisions = new ArrayList<>();
        List<ToolApprovalOutcome> outcomes = new ArrayList<>();
        for (int i = 0; i < keys.size(); i++) {
            String key = keys.get(i);
            Verdict verdict = verdicts.get(i);
            ToolCallDecision owner = ownerDecisions == null ? null : ownerDecisions.decisionOn(key);
            if (owner != null && !owner.allowed()) {
                decisions.add(owner);
                outcomes.add(null);
                continue;
            }
            switch (verdict.kind()) {
                case DENY -> {
                    decisions.add(ToolCallDecision.deny(key, verdict.denyMessage()));
                    outcomes.add(verdict.outcome());
                }
                case ALLOW -> {
                    decisions.add(ToolCallDecision.allow(key));
                    outcomes.add(approvals.decidedByOwner(sessionId, key) ? null : verdict.outcome());
                }
                case ASK -> {
                    if (ownerDecisions != null) {
                        if (owner == null) {
                            throw new IllegalStateException("No decision on tool call " + key + " of session " + sessionId);
                        }
                        decisions.add(owner);
                        outcomes.add(null);
                    } else {
                        decisions.add(ToolCallDecision.deny(key, ToolApprovals.NO_ONE_TO_ASK_MESSAGE));
                        outcomes.add(ToolApprovalOutcome.NO_ONE_TO_ASK);
                    }
                }
            }
        }
        ToolExecutionResult result = delegate.executeToolCalls(prompt, chatResponse, new ToolCallDecisions(decisions));
        for (int i = 0; i < keys.size(); i++) {
            if (outcomes.get(i) != null) {
                approvals.decidedByPolicy(sessionId, keys.get(i), reply.getToolCalls().get(i).name(), outcomes.get(i));
            }
        }
        return result;
    }

    private List<Verdict> verdicts(AssistantMessage reply) {
        return reply.getToolCalls().stream().map(this::verdict).toList();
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
