package ai.javaclaw.agent;

/** The owner's answer to a tool call that waits for approval. */
public enum ToolDecision {

    /** Run this call. */
    ALLOW_ONCE("allow", true, false),

    /** Run this call and every later call of its tool, without asking. */
    ALLOW_ALWAYS("allow_always", true, true),

    /** Don't run this call. */
    DENY_ONCE("deny", false, false),

    /** Don't run this call, nor any later call of its tool. */
    DENY_ALWAYS("deny_always", false, true);

    private final String value;
    private final boolean allows;
    private final boolean always;

    ToolDecision(String value, boolean allows, boolean always) {
        this.value = value;
        this.allows = allows;
        this.always = always;
    }

    /** As the web chat sends it. */
    public String value() {
        return value;
    }

    /** Whether the call runs. */
    public boolean allows() {
        return allows;
    }

    /** Whether it also decides every later call of the tool, as a grant. */
    public boolean always() {
        return always;
    }

    /**
     * The decision the web chat names.
     *
     * @throws IllegalArgumentException if it names none
     */
    public static ToolDecision of(String value) {
        for (ToolDecision decision : values()) {
            if (decision.value.equals(value)) {
                return decision;
            }
        }
        throw new IllegalArgumentException("Unknown decision " + value);
    }
}
