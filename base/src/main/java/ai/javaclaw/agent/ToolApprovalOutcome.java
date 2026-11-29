package ai.javaclaw.agent;

/** What became of a tool call that needed the owner's approval. */
public enum ToolApprovalOutcome {

    /** The owner allowed it, and it runs. */
    ALLOWED("allowed"),

    /** The owner denied it; the model is told so. */
    DENIED("denied"),

    /** The owner sent a new message instead of deciding; it was not run. */
    MOVED_ON("moved_on"),

    /** The tool is in {@code agent.approval.deny}; it was refused without asking. */
    DENIED_BY_POLICY("denied_by_policy"),

    /** Nobody could be asked where the request came from; it was not run. */
    NO_ONE_TO_ASK("no_one_to_ask");

    private final String value;

    ToolApprovalOutcome(String value) {
        this.value = value;
    }

    /** As the log and the web chat name it. */
    public String value() {
        return value;
    }
}
