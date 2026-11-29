package ai.javaclaw.agent;

/**
 * One request to the {@link Agent}.
 *
 * @param conversation the conversation the request belongs to
 * @param sessionId    the session of that conversation the request goes to; null for the
 *                     conversation's active session (see {@link ChatSessions})
 * @param kind         what a session this starts is for; an existing session keeps its kind
 * @param channel      where a session this starts came from; an existing session keeps its channel
 * @param input        the message or prompt
 * @param canAsk       whether the caller can ask the owner to approve a tool call and send the
 *                     decision back ({@link Agent#decide}). When it can't, every call that needs
 *                     approval is denied right away and the answer goes on without it.
 * @param canGrant     whether the owner may also decide every later call of the tool there ("Always
 *                     allow", "Always deny"); only where they can be asked
 */
public record AgentRequest(ConversationKey conversation, String sessionId, SessionKind kind, SessionChannel channel,
                           String input, boolean canAsk, boolean canGrant) {

    /** A request whose caller cannot ask the owner anything. */
    public AgentRequest(ConversationKey conversation, String sessionId, SessionKind kind, SessionChannel channel, String input) {
        this(conversation, sessionId, kind, channel, input, false, false);
    }

    /** A request to the conversation's active session, whose caller cannot ask the owner anything. */
    public AgentRequest(ConversationKey conversation, SessionKind kind, SessionChannel channel, String input) {
        this(conversation, null, kind, channel, input);
    }

    /** A message the owner sent in a chat on {@code channel}, to the conversation's active session. */
    public static AgentRequest chat(ConversationKey conversation, SessionChannel channel, String message) {
        return new AgentRequest(conversation, null, SessionKind.CHAT, channel, message);
    }

    /** A message the owner sent in one particular session of a chat on {@code channel}. */
    public static AgentRequest chat(ConversationKey conversation, String sessionId, SessionChannel channel, String message) {
        return new AgentRequest(conversation, sessionId, SessionKind.CHAT, channel, message);
    }

    /** This request, from a caller that can ask the owner to approve tool calls, once at a time. */
    public AgentRequest askingTheOwner() {
        return new AgentRequest(conversation, sessionId, kind, channel, input, true, false);
    }

    /**
     * This request, from a caller that can ask the owner to approve tool calls and offer them to
     * always allow or always deny a tool.
     */
    public AgentRequest askingTheOwnerForGrants() {
        return new AgentRequest(conversation, sessionId, kind, channel, input, true, true);
    }
}
