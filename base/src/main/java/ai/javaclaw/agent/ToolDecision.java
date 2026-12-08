package ai.javaclaw.agent;

import java.util.Locale;

/** The owner's answer to a tool call that waits for approval. */
public enum ToolDecision {

    /** Run this call. */
    ALLOW(true, false),

    /** Run this call and every later call of its tool, without asking. */
    ALLOW_ALWAYS(true, true),

    /** Don't run this call. */
    DENY(false, false),

    /** Don't run this call, nor any later call of its tool. */
    DENY_ALWAYS(false, true);

    private final boolean allows;
    private final boolean always;

    ToolDecision(boolean allows, boolean always) {
        this.allows = allows;
        this.always = always;
    }

    /** As the web chat sends it. */
    public String value() {
        return name().toLowerCase(Locale.ROOT);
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
        return valueOf(value.toUpperCase(Locale.ROOT));
    }
}
