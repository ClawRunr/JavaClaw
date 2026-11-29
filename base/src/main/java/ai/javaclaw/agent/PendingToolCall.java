package ai.javaclaw.agent;

/**
 * A tool call a parked session waits on.
 *
 * @param key       what a decision names the call by: its id, or {@code #<position>} when it has none
 * @param name      the tool
 * @param arguments the arguments, in full, as the model gave them
 * @param decided   the owner's decision on it while other calls of the same reply still wait;
 *                  {@code null} while it waits itself
 */
public record PendingToolCall(String key, String name, String arguments, ToolApprovalOutcome decided) {

    /** Whether it still waits for the owner's decision. */
    public boolean awaitsDecision() {
        return decided == null;
    }
}
