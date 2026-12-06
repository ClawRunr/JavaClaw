package ai.javaclaw.agent;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springaicommunity.session.turn.advisor.TurnStatusAdvisor;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.model.tool.ToolCallDecision;
import org.springframework.ai.session.advisor.SessionMemoryAdvisor;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

@Component
public class DefaultAgent implements Agent {

    private static final Logger log = LoggerFactory.getLogger(DefaultAgent.class);

    private final ChatClient chatClient;
    private final ChatSessions chatSessions;
    private final SessionTitles sessionTitles;
    private final ToolApprovals approvals;
    private final SessionTurns turns;

    public DefaultAgent(ChatClient chatClient, ChatSessions chatSessions, SessionTitles sessionTitles,
                        ToolApprovals approvals, SessionTurns turns) {
        this.chatClient = chatClient;
        this.chatSessions = chatSessions;
        this.sessionTitles = sessionTitles;
        this.approvals = approvals;
        this.turns = turns;
    }

    /** Returns the whole reply, so nobody is asked: a call that needs approval is denied. */
    @Override
    public String respondTo(AgentRequest request) {
        String sessionId = sessionOf(request);
        String reply = turns.run(sessionId, () -> newText(sessionId, _ -> {},
                events -> ask(request, sessionId, false, events).call().content()));
        afterExchange(request, sessionId);
        return reply;
    }

    @Override
    public void respondTo(AgentRequest request, Consumer<AgentEvent> events) {
        String sessionId = sessionOf(request);
        try {
            turns.run(sessionId, () -> newText(sessionId, events, reported -> {
                stream(() -> ask(request, sessionId, request.canAsk(), reported), reported);
                return null;
            }));
            afterExchange(request, sessionId);
            if (request.canAsk()) {
                reportAwaitingApproval(sessionId, request.canGrant(), events);
            }
            events.accept(new AgentEvent.Done());
        } catch (RuntimeException e) {
            log.warn("Streaming response failed for conversation {}", request.conversation(), e);
            events.accept(new AgentEvent.Failed(summarizeError(e)));
        }
    }

    /** Returns the whole answer, so nobody is asked: a call that needs approval is denied. */
    @Override
    public <T> T prompt(AgentRequest request, Class<T> result) {
        String sessionId = sessionOf(request);
        return turns.run(sessionId, () -> newText(sessionId, _ -> {},
                events -> ask(request, sessionId, false, events).call().entity(result)));
    }

    @Override
    public void decide(ConversationKey conversation, String sessionId, String toolCallKey, ToolDecision toolDecision,
                       boolean canGrant, Consumer<AgentEvent> events) {
        if (!chatSessions.isSessionOf(conversation, sessionId)) {
            throw new IllegalArgumentException("Session " + sessionId + " is not one of " + conversation + "'s");
        }
        ToolApprovals.Decision decision = approvals.decide(sessionId, toolCallKey, toolDecision, canGrant);
        decision.calls().forEach(call -> events.accept(
                new AgentEvent.Decided(call.key(), call.name(), call.decided(), decision.resumes())));
        if (!decision.resumes()) {
            return;
        }
        // The allowed calls run first thing in the resumed turn; their results are reported like any other
        List<String> allowed = decision.decisions().decisions().stream()
                .filter(ToolCallDecision::allowed)
                .map(ToolCallDecision::toolCallId)
                .toList();
        try {
            turns.run(sessionId, () -> stream(() -> chatClient.prompt()
                    .advisors(TurnStatusAdvisor.decisions(sessionId, decision.decisions()))
                    .toolContext(Map.of(ToolApprovals.CAN_ASK_TOOL_CONTEXT_KEY, true))
                    .advisors(new ToolCallObservingAdvisor(sessionId, events, allowed)), events));
            reportAwaitingApproval(sessionId, canGrant, events);
            events.accept(new AgentEvent.Done());
        } catch (RuntimeException e) {
            log.warn("Resuming session {} after a tool approval failed", sessionId, e);
            events.accept(new AgentEvent.Failed(summarizeError(e)));
        } finally {
            approvals.resumed(sessionId);
        }
    }

    /** Streams the answer, or calls for it whole when the configured model cannot stream. */
    private static void stream(Supplier<ChatClient.ChatClientRequestSpec> spec, Consumer<AgentEvent> events) {
        try {
            spec.get()
                    .stream()
                    .content()
                    .doOnNext(token -> events.accept(new AgentEvent.Token(token)))
                    .blockLast();
        } catch (UnsupportedOperationException e) {
            // The configured model cannot stream — fall back to the blocking call, still reporting tools
            String answer = spec.get().call().content();
            events.accept(new AgentEvent.Token(answer == null ? "" : answer));
        }
    }

    /**
     * Runs a turn that brings new text. When the session is parked on tool calls, the turn advisor
     * denies them first because the owner moved on; that is logged and reported as soon as the turn
     * reports anything, or when it ends.
     */
    private <T> T newText(String sessionId, Consumer<AgentEvent> events, Function<Consumer<AgentEvent>, T> turn) {
        String questionId = approvals.pendingQuestion(sessionId).orElse(null);
        if (questionId == null) {
            return turn.apply(events);
        }
        AtomicBoolean checked = new AtomicBoolean();
        Runnable movedOn = () -> {
            if (checked.compareAndSet(false, true)) {
                approvals.movedOn(sessionId, questionId).forEach(call -> events.accept(
                        new AgentEvent.Decided(call.key(), call.name(), ToolApprovalOutcome.MOVED_ON, false)));
            }
        };
        try {
            return turn.apply(event -> {
                movedOn.run();
                events.accept(event);
            });
        } finally {
            movedOn.run();
        }
    }

    /** Reports the calls the session now waits on, if it does. */
    private void reportAwaitingApproval(String sessionId, boolean canGrant, Consumer<AgentEvent> events) {
        List<PendingToolCall> pending = approvals.pending(sessionId);
        if (!pending.isEmpty()) {
            events.accept(new AgentEvent.AwaitingApproval(pending, canGrant));
        }
    }

    /**
     * The session the request goes to: the one it names, or else the conversation's active session.
     *
     * @throws IllegalArgumentException if the request names a session of another conversation
     */
    private String sessionOf(AgentRequest request) {
        if (request.sessionId() == null) {
            return chatSessions.active(request.conversation(), request.kind(), request.channel());
        }
        if (!chatSessions.isSessionOf(request.conversation(), request.sessionId())) {
            throw new IllegalArgumentException("Session " + request.sessionId() + " is not one of " + request.conversation() + "'s");
        }
        return request.sessionId();
    }

    /** A chat session gets a title after its first exchange; tasks' sessions are never listed. */
    private void afterExchange(AgentRequest request, String sessionId) {
        if (request.kind() == SessionKind.CHAT) {
            sessionTitles.afterExchange(request.conversation(), sessionId);
        }
    }

    /**
     * Every request names its session, says whether its caller can ask the owner to approve a tool
     * call, and observes its tool calls.
     */
    private ChatClient.ChatClientRequestSpec ask(AgentRequest request, String sessionId, boolean canAsk,
                                                 Consumer<AgentEvent> events) {
        return chatClient
                .prompt(request.input())
                .toolContext(Map.of(ToolApprovals.CAN_ASK_TOOL_CONTEXT_KEY, canAsk))
                .advisors(a -> a.param(SessionMemoryAdvisor.SESSION_ID_CONTEXT_KEY, sessionId)
                        .advisors(new ToolCallObservingAdvisor(sessionId, events)));
    }

    private static String summarizeError(Throwable ex) {
        String message = ex.getMessage();
        return message == null || message.isBlank() ? ex.getClass().getSimpleName() : message;
    }
}
