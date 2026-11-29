package ai.javaclaw.agent;

import java.util.function.Consumer;

public interface Agent {

    /**
     * Answers a request and returns the whole reply. Nobody is asked to approve a tool call: a
     * call that needs approval is denied.
     */
    String respondTo(AgentRequest request);

    /**
     * Answers a request, reporting progress as {@link AgentEvent}s. Where the events go —
     * WebSocket, SSE, console — is entirely the caller's concern. When the request
     * {@linkplain AgentRequest#canAsk() can ask} the owner, an answer that stops on tool calls
     * waiting for approval reports {@link AgentEvent.AwaitingApproval}; it goes on with
     * {@link #decide}.
     */
    void respondTo(AgentRequest request, Consumer<AgentEvent> events);

    /** Answers a request as an instance of {@code result}. Nobody is asked to approve a tool call. */
    <T> T prompt(AgentRequest request, Class<T> result);

    /**
     * The owner's decision on a tool call a session of the conversation waits on. Reports
     * {@link AgentEvent.Decided}; when no other call waits any more, the answer goes on and is
     * reported like the one of {@link #respondTo(AgentRequest, Consumer)}.
     *
     * @throws IllegalArgumentException if the session is not one of the conversation's, does not
     *                                  wait on that call, or the call was decided already
     */
    void decide(ConversationKey conversation, String sessionId, String toolCallKey, boolean allow, Consumer<AgentEvent> events);
}
