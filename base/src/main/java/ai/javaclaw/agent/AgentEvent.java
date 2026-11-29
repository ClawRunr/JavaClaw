package ai.javaclaw.agent;

import java.util.List;

/**
 * Something the agent produced while answering. Callers that render progress consume these as a
 * single stream; the sequence is zero or more {@link Token}/{@link ToolCall}/{@link ToolResult}/
 * {@link Decided} events, at most one {@link AwaitingApproval}, terminated by exactly one
 * {@link Done} or {@link Failed}. A decision on one of several waiting calls ({@link Agent#decide})
 * reports only its {@link Decided} event.
 */
public sealed interface AgentEvent {

    /**
     * The answer stopped on tool calls that wait for the owner's approval; it goes on once every
     * call that waits is decided ({@link Agent#decide}). Followed by {@link Done}.
     *
     * @param calls    the calls that wait, in order, each with its decision while others still wait
     * @param canGrant whether the owner may always allow or always deny the tool here
     */
    record AwaitingApproval(List<PendingToolCall> calls, boolean canGrant) implements AgentEvent {

        /** Calls the owner decides once at a time. */
        public AwaitingApproval(List<PendingToolCall> calls) {
            this(calls, false);
        }
    }

    /**
     * A tool call that waited for approval was decided: by the owner, by a grant the owner's
     * decision on another call of its tool created, or by a new message.
     *
     * @param resumes whether the answer now goes on: this was the last call that waited
     */
    record Decided(String key, String name, ToolApprovalOutcome outcome, boolean resumes) implements AgentEvent {}

    /** A piece of the answer, as it arrives from the model. */
    record Token(String text) implements AgentEvent {}

    /** The model asked for a tool; {@code input} is the raw JSON arguments. */
    record ToolCall(String id, String name, String input) implements AgentEvent {}

    /** A tool returned. {@code id} matches the {@link ToolCall} that started it. */
    record ToolResult(String id, String name, String output) implements AgentEvent {}

    /** The answer is complete. Always the last event. */
    record Done() implements AgentEvent {}

    /** The answer failed. Always the last event; tokens already emitted still stand. */
    record Failed(String message) implements AgentEvent {}
}
