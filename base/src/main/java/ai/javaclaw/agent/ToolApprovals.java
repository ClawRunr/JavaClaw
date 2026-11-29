package ai.javaclaw.agent;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springaicommunity.session.turn.Answer;
import org.springaicommunity.session.turn.Question;
import org.springaicommunity.session.turn.ToolConfirmationQuestion;
import org.springaicommunity.session.turn.TurnEventTypes;
import org.springaicommunity.session.turn.TurnService;
import org.springaicommunity.session.turn.advisor.TurnStatusAdvisor;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.model.tool.ToolCallDecision;
import org.springframework.ai.model.tool.ToolCallDecisions;
import org.springframework.ai.session.EventFilter;
import org.springframework.ai.session.Session;
import org.springframework.ai.session.SessionEvent;
import org.springframework.ai.session.SessionService;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The owner's approval of tool calls. Every call of the main agent needs it: the turn parks on the
 * calls with Spring AI's tool call confirmation and the Session Extensions turn advisor, and resumes
 * once each waiting call is decided. A parked turn is kept in the session log, so it survives a
 * restart.
 *
 * <p>Every outcome is logged here, as one INFO line per call: the session, the call's key, the tool,
 * the {@link ToolApprovalOutcome} and the channel the session belongs to. Arguments are never logged.
 */
@Component
public class ToolApprovals {

    private static final Logger log = LoggerFactory.getLogger(ToolApprovals.class);

    /** What the model is told about a call the owner denied. */
    public static final String DENY_MESSAGE = "The user did not approve this action. Do not call it again for this request.";

    /** What the model is told about a call of a tool in {@code agent.approval.deny}. */
    public static final String BLOCKED_BY_POLICY_MESSAGE = "This tool is blocked by JavaClaw's settings.";

    /** What the model is told about a call nobody could be asked about. */
    public static final String NO_ONE_TO_ASK_MESSAGE = "No one could be asked to approve this action here, so it was not run.";

    /**
     * The newest question and answer events of a session. The turn that moved on from a question
     * answers it first and asks at most one new question, so its answer and the question are
     * among them. (The library's own filter reads only the newest one.)
     */
    private static final EventFilter RECENT_QUESTIONS_AND_ANSWERS = EventFilter.builder()
            .eventTypes(Set.of(TurnEventTypes.QUESTION, TurnEventTypes.ANSWER))
            .lastN(8)
            .build();

    private final SessionService sessionService;
    private final TurnService turns;
    private final ToolGrants grants;

    /**
     * The owner's decisions on some of the calls of a parked reply while others still wait, by
     * session. Kept in memory only: after a restart the owner decides them again.
     */
    private final Map<String, Decided> decided = new ConcurrentHashMap<>();

    public ToolApprovals(SessionService sessionService, TurnService turns, ToolGrants grants) {
        this.sessionService = sessionService;
        this.turns = turns;
        this.grants = grants;
    }

    /**
     * The calls the session waits on, in order, each with the owner's decision when other calls of
     * the same reply still wait.
     *
     * @return empty when the session is not parked on tool calls
     */
    public List<PendingToolCall> pending(String sessionId) {
        Asked asked = asked(sessionId);
        if (asked == null) {
            return List.of();
        }
        Decided decisions = decided.get(sessionId);
        Map<String, ToolApprovalOutcome> outcomes = decisions != null && decisions.questionId().equals(asked.questionId())
                ? decisions.outcomes() : Map.of();
        return asked.waiting().stream()
                .map(call -> new PendingToolCall(call.key(), call.name(), call.arguments(), outcomes.get(call.key())))
                .toList();
    }

    /**
     * Records the owner's decision on one call the session waits on, and logs it. "Always allow"
     * and "Always deny" also grant the call's tool that effect from now on, and decide the other
     * calls of the same tool that wait in the same reply the same way.
     *
     * @param canGrant whether the caller may make a lasting decision ({@link ToolDecision#always()})
     * @return the calls decided, with the decisions on every call of the paused reply once none
     * waits any more, to resume the turn with. After a resume, call {@link #resumed}.
     * @throws IllegalArgumentException if the session is not parked with that call waiting, the call
     *                                  was decided already, or the decision is a lasting one the
     *                                  caller may not make
     */
    Decision decide(String sessionId, String toolCallKey, ToolDecision decision, boolean canGrant) {
        if (decision.always() && !canGrant) {
            throw new IllegalArgumentException("A lasting decision on tool call " + toolCallKey + " of session " + sessionId
                    + " cannot be made here");
        }
        Asked asked = asked(sessionId);
        ToolConfirmationQuestion.ToolCall call = asked == null ? null : asked.waiting().stream()
                .filter(waiting -> waiting.key().equals(toolCallKey))
                .findFirst()
                .orElse(null);
        if (call == null) {
            throw new IllegalArgumentException("Session " + sessionId + " is not waiting for a decision on tool call " + toolCallKey);
        }
        Map<String, ToolApprovalOutcome> decidedNow = new LinkedHashMap<>();
        Decided after = decided.compute(sessionId, (_, current) -> {
            Decided decisions = current == null || !current.questionId().equals(asked.questionId())
                    ? new Decided(asked.questionId(), Map.of(), false) : current;
            if (decisions.resuming() || decisions.outcomes().containsKey(toolCallKey)) {
                throw new IllegalArgumentException("Tool call " + toolCallKey + " of session " + sessionId + " is decided already");
            }
            decidedNow.clear();
            decidedNow.put(toolCallKey, outcome(decision));
            if (decision.always()) {
                // The new grant decides the other calls of the tool that wait in this reply
                asked.waiting().stream()
                        .filter(other -> other.name().equals(call.name()) && !decisions.outcomes().containsKey(other.key()))
                        .forEach(other -> decidedNow.putIfAbsent(other.key(),
                                decision.allows() ? ToolApprovalOutcome.ALLOWED_BY_GRANT : ToolApprovalOutcome.DENIED_BY_GRANT));
            }
            return decisions.with(decidedNow, asked.waiting().size());
        });
        if (decision.always()) {
            ToolGrants.Grant grant = grants.grant(call.name(), decision.allows() ? ToolGrants.Effect.ALLOW : ToolGrants.Effect.DENY);
            decidedNow.values().stream()
                    .filter(outcome -> outcome == ToolApprovalOutcome.ALLOWED_BY_GRANT || outcome == ToolApprovalOutcome.DENIED_BY_GRANT)
                    .forEach(_ -> grants.used(grant.id()));
        }
        List<PendingToolCall> calls = new ArrayList<>();
        decidedNow.forEach((key, outcome) -> {
            log(sessionId, key, call.name(), outcome);
            calls.add(new PendingToolCall(key, call.name(), "", outcome));
        });
        return new Decision(List.copyOf(calls), after.resuming() ? toolCallDecisions(asked.question(), after.outcomes()) : null);
    }

    /**
     * Whether this call of the session was decided here, for the turn that is resuming now: by the
     * owner, or by a grant the owner's decision just created. It is logged already (and a grant's
     * use counted), so the tool-calling manager leaves it alone.
     */
    public boolean decidedByOwner(String sessionId, String toolCallKey) {
        Decided decisions = decided.get(sessionId);
        return decisions != null && decisions.resuming() && decisions.outcomes().containsKey(toolCallKey);
    }

    private static ToolApprovalOutcome outcome(ToolDecision decision) {
        return switch (decision) {
            case ALLOW_ONCE -> ToolApprovalOutcome.ALLOWED;
            case ALLOW_ALWAYS -> ToolApprovalOutcome.ALLOWED_ALWAYS;
            case DENY_ONCE -> ToolApprovalOutcome.DENIED;
            case DENY_ALWAYS -> ToolApprovalOutcome.DENIED_ALWAYS;
        };
    }

    /** The turn that the owner's decisions resumed has finished, or failed. */
    void resumed(String sessionId) {
        decided.computeIfPresent(sessionId, (_, decisions) -> decisions.resuming() ? null : decisions);
    }

    /**
     * Denies every waiting call of a paused reply because nobody can be asked where the request
     * came from, and logs each.
     *
     * @param reply    the paused reply, with its tool calls
     * @param awaiting the keys of the calls that wait for a decision
     * @return a decision for every call of the reply; a call that does not wait is allowed
     */
    ToolCallDecisions noOneToAsk(String sessionId, AssistantMessage reply, Collection<String> awaiting) {
        List<String> keys = ToolCallDecisions.toolCallKeys(reply);
        List<ToolCallDecision> decisions = new ArrayList<>(keys.size());
        for (int i = 0; i < keys.size(); i++) {
            String key = keys.get(i);
            if (awaiting.contains(key)) {
                log(sessionId, key, reply.getToolCalls().get(i).name(), ToolApprovalOutcome.NO_ONE_TO_ASK);
                decisions.add(ToolCallDecision.deny(key, NO_ONE_TO_ASK_MESSAGE));
            } else {
                decisions.add(ToolCallDecision.allow(key));
            }
        }
        return new ToolCallDecisions(decisions);
    }

    /**
     * The question a parked session waits on, to check after a new message went to it whether the
     * message moved on from it ({@link #movedOn}).
     *
     * @return empty when the session is not parked on tool calls
     */
    Optional<String> pendingQuestion(String sessionId) {
        return Optional.ofNullable(asked(sessionId)).map(Asked::questionId);
    }

    /**
     * Whether a new message moved on from the question: the turn advisor closed it with every call
     * denied for that reason. Logs each call that waited, once.
     *
     * @return the calls that were not run, empty when the question is still open or was answered
     * another way (a decision that landed first)
     */
    List<PendingToolCall> movedOn(String sessionId, String questionId) {
        List<SessionEvent> events = sessionService.getEvents(sessionId, RECENT_QUESTIONS_AND_ANSWERS);
        SessionEvent question = events.stream().filter(event -> event.getId().equals(questionId)).findFirst().orElse(null);
        Answer answer = events.stream()
                .filter(event -> TurnEventTypes.ANSWER.equals(event.getType()))
                .map(Answer::from)
                .filter(candidate -> candidate.questionEventId().equals(questionId))
                .findFirst()
                .orElse(null);
        if (question == null || answer == null || !(answer.value() instanceof List<?>)) {
            return List.of();
        }
        boolean abandoned = ToolConfirmationQuestion.decisions(answer).decisions().stream()
                .allMatch(decision -> !decision.allowed() && TurnStatusAdvisor.ABANDONED_DENY_MESSAGE.equals(decision.message()));
        if (!abandoned) {
            return List.of();
        }
        decided.computeIfPresent(sessionId, (_, decisions) -> decisions.questionId().equals(questionId) ? null : decisions);
        List<PendingToolCall> notRun = new ArrayList<>();
        for (ToolConfirmationQuestion.ToolCall call : ToolConfirmationQuestion.from(question).toolCalls()) {
            if (call.awaitingDecision()) {
                log(sessionId, call.key(), call.name(), ToolApprovalOutcome.MOVED_ON);
                notRun.add(new PendingToolCall(call.key(), call.name(), call.arguments(), ToolApprovalOutcome.MOVED_ON));
            }
        }
        return notRun;
    }

    /**
     * Logs a call the policy decided without asking: refused for the deny list, or decided by a
     * grant.
     */
    public void decidedByPolicy(String sessionId, String toolCallKey, String toolName, ToolApprovalOutcome outcome) {
        log(sessionId, toolCallKey, toolName, outcome);
    }

    /** The one place an outcome is logged, with the channel the session belongs to. */
    private void log(String sessionId, String toolCallKey, String toolName, ToolApprovalOutcome outcome) {
        log.info("Tool approval: session={} toolCall={} tool={} outcome={} channel={}", sessionId, toolCallKey, toolName,
                outcome.value(), channel(sessionId));
    }

    /** The channel the session came from, as its metadata names it. */
    private String channel(String sessionId) {
        try {
            Session session = sessionService.findById(sessionId);
            Object channel = session == null ? null : session.metadata().get(SessionChannel.ATTRIBUTE);
            return channel == null ? "unknown" : channel.toString();
        } catch (RuntimeException e) {
            return "unknown";
        }
    }

    /** The question the session is parked on, or null when it is not parked on tool calls. */
    private Asked asked(String sessionId) {
        if (!turns.status(sessionId).isParked()) {
            return null;
        }
        SessionEvent pending = turns.pendingQuestion(sessionId);
        if (pending == null) {
            return null;
        }
        Question question = Question.from(pending);
        if (!Question.KIND_TOOL_CONFIRMATION.equals(question.kind())) {
            return null;
        }
        return new Asked(pending.getId(), ToolConfirmationQuestion.from(question));
    }

    /** The decisions on every call of the reply: as the owner decided, and allowed for a call that does not wait. */
    private static ToolCallDecisions toolCallDecisions(ToolConfirmationQuestion question, Map<String, ToolApprovalOutcome> outcomes) {
        return new ToolCallDecisions(question.toolCalls().stream()
                .map(call -> {
                    ToolApprovalOutcome outcome = outcomes.get(call.key());
                    if (outcome == ToolApprovalOutcome.DENIED || outcome == ToolApprovalOutcome.DENIED_ALWAYS) {
                        return ToolCallDecision.deny(call.key(), DENY_MESSAGE);
                    }
                    if (outcome == ToolApprovalOutcome.DENIED_BY_GRANT) {
                        return ToolCallDecision.deny(call.key(), BLOCKED_BY_POLICY_MESSAGE);
                    }
                    return ToolCallDecision.allow(call.key());
                })
                .toList());
    }

    /**
     * The owner's decision on one call.
     *
     * @param calls     the calls it decided: the one, and with a lasting decision the other calls of
     *                  its tool that waited in the same reply
     * @param decisions the decisions to resume the turn with, once no call waits any more; null
     *                  while others still wait
     */
    record Decision(List<PendingToolCall> calls, ToolCallDecisions decisions) {

        boolean resumes() {
            return decisions != null;
        }
    }

    /** A question a session is parked on, by its event id. */
    private record Asked(String questionId, ToolConfirmationQuestion question) {

        List<ToolConfirmationQuestion.ToolCall> waiting() {
            return question.toolCalls().stream().filter(ToolConfirmationQuestion.ToolCall::awaitingDecision).toList();
        }
    }

    /**
     * The owner's decisions on the calls of one question so far.
     *
     * @param resuming whether every waiting call is decided and the turn resumes
     */
    private record Decided(String questionId, Map<String, ToolApprovalOutcome> outcomes, boolean resuming) {

        Decided with(Map<String, ToolApprovalOutcome> decidedNow, int waiting) {
            Map<String, ToolApprovalOutcome> more = new LinkedHashMap<>(outcomes);
            more.putAll(decidedNow);
            return new Decided(questionId, Map.copyOf(more), more.size() == waiting);
        }
    }
}
