package ai.javaclaw.agent;

import org.springaicommunity.session.turn.advisor.TurnStatusAdvisor;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.CallAdvisor;
import org.springframework.ai.chat.client.advisor.api.CallAdvisorChain;
import org.springframework.ai.chat.client.advisor.api.StreamAdvisor;
import org.springframework.ai.chat.client.advisor.api.StreamAdvisorChain;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallDecisions;
import org.springframework.ai.session.advisor.SessionContexts;
import reactor.core.publisher.Flux;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Where nobody can be asked to approve a tool call — a messaging channel, a scheduled task, the
 * Vaadin chat — a turn that parks on calls waiting for approval is resumed right away with every
 * waiting call denied ({@link ToolApprovals#NO_ONE_TO_ASK_MESSAGE}), until the answer ends without
 * one. The caller never sees the pause. Whether the caller can ask is its own say, under
 * {@link #CAN_ASK_CONTEXT_KEY}; without it, nobody can.
 *
 * <p>Sits outside the turn advisor, so each resume is a call of its own on the parked session.
 */
public class NoOneToAskAdvisor implements CallAdvisor, StreamAdvisor {

    /** Whether the caller can ask the owner: {@code true} leaves a parked turn parked. */
    public static final String CAN_ASK_CONTEXT_KEY = "javaclaw_can_ask";

    /** Outside {@link TurnStatusAdvisor}. */
    public static final int ORDER = TurnStatusAdvisor.DEFAULT_ORDER - 100;

    /** How often one request resumes before it gives up, should the model keep calling tools. */
    static final int MAX_RESUMES = 25;

    private final ToolApprovals approvals;

    public NoOneToAskAdvisor(ToolApprovals approvals) {
        this.approvals = approvals;
    }

    @Override
    public ChatClientResponse adviseCall(ChatClientRequest request, CallAdvisorChain chain) {
        if (canAsk(request)) {
            return chain.nextCall(request);
        }
        String sessionId = SessionContexts.sessionId(request.context());
        ChatClientResponse response = chain.nextCall(request);
        for (int resumes = 0; isPaused(response.chatResponse()); resumes++) {
            checkLimit(sessionId, resumes);
            response = chain.copy(this).nextCall(denyAll(request, sessionId, response.chatResponse()));
        }
        return response;
    }

    @Override
    public Flux<ChatClientResponse> adviseStream(ChatClientRequest request, StreamAdvisorChain chain) {
        if (canAsk(request)) {
            return chain.nextStream(request);
        }
        String sessionId = SessionContexts.sessionId(request.context());
        return stream(request, chain.nextStream(request), chain, sessionId, 0);
    }

    /** The answer, with the paused chunk left out and the resume streamed after it. */
    private Flux<ChatClientResponse> stream(ChatClientRequest request, Flux<ChatClientResponse> answer,
                                            StreamAdvisorChain chain, String sessionId, int resumes) {
        AtomicReference<ChatResponse> paused = new AtomicReference<>();
        return answer
                .filter(response -> {
                    if (isPaused(response.chatResponse())) {
                        paused.set(response.chatResponse());
                        return false;
                    }
                    return true;
                })
                .concatWith(Flux.defer(() -> {
                    ChatResponse reply = paused.get();
                    if (reply == null) {
                        return Flux.empty();
                    }
                    checkLimit(sessionId, resumes);
                    ChatClientRequest resume = denyAll(request, sessionId, reply);
                    return stream(request, chain.copy(this).nextStream(resume), chain, sessionId, resumes + 1);
                }));
    }

    private static boolean isPaused(ChatResponse response) {
        return ToolCallDecisions.isAwaitingDecision(response);
    }

    private static void checkLimit(String sessionId, int resumes) {
        if (resumes >= MAX_RESUMES) {
            throw new IllegalStateException("Session " + sessionId + " kept asking for tool calls nobody could approve; gave up after "
                    + MAX_RESUMES + " denials");
        }
    }

    /**
     * The request that resumes the parked session with every waiting call of the paused reply
     * denied: the original request without its user message, which the session already holds.
     */
    private ChatClientRequest denyAll(ChatClientRequest request, String sessionId, ChatResponse paused) {
        AssistantMessage reply = paused.getResults().stream()
                .map(Generation::getOutput)
                .filter(AssistantMessage::hasToolCalls)
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("The paused reply of session " + sessionId + " has no tool calls"));
        ToolCallDecisions decisions = approvals.noOneToAsk(sessionId, reply, ToolCallDecisions.awaitingDecision(paused));
        List<Message> withoutQuestion = request.prompt().getInstructions().stream()
                .filter(message -> !(message instanceof UserMessage))
                .toList();
        return request.mutate()
                .prompt(new Prompt(withoutQuestion, request.prompt().getOptions()))
                .context(TurnStatusAdvisor.TOOL_CALL_DECISIONS_CONTEXT_KEY, decisions)
                .build();
    }

    private static boolean canAsk(ChatClientRequest request) {
        return Boolean.TRUE.equals(request.context().get(CAN_ASK_CONTEXT_KEY));
    }

    @Override
    public String getName() {
        return "noOneToAskAdvisor";
    }

    @Override
    public int getOrder() {
        return ORDER;
    }
}
