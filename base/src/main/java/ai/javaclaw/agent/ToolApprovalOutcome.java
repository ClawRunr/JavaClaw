package ai.javaclaw.agent;

import java.util.Locale;

/** What became of a tool call that needed the owner's approval. */
public enum ToolApprovalOutcome {

    /** The owner allowed it, and it runs. */
    ALLOWED,

    /** The owner denied it; the model is told so. */
    DENIED,

    /** The owner allowed it and every later call of its tool ("Always allow"). */
    ALLOWED_ALWAYS,

    /** The owner denied it and every later call of its tool ("Always deny"). */
    DENIED_ALWAYS,

    /** An "Always allow" grant for its tool let it run without asking. */
    ALLOWED_BY_GRANT,

    /** An "Always deny" grant for its tool refused it without asking. */
    DENIED_BY_GRANT,

    /** The owner sent a new message instead of deciding; it was not run. */
    MOVED_ON,

    /** The tool is in {@code agent.approval.deny}; it was refused without asking. */
    DENIED_BY_POLICY,

    /** Nobody could be asked where the request came from; it was not run. */
    NO_ONE_TO_ASK;

    /** As the log and the web chat name it. */
    public String value() {
        return name().toLowerCase(Locale.ROOT);
    }
}
