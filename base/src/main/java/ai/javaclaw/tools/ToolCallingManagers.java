package ai.javaclaw.tools;

import org.springframework.ai.model.tool.ToolCallConfirmationPolicy;
import org.springframework.ai.model.tool.ToolCallingManager;

/**
 * The {@link ToolCallingManager}s the agents' tool-calling advisors run tools with.
 */
public final class ToolCallingManagers {

    /** Every tool call needs the owner's confirmation before it runs. */
    public static final ToolCallConfirmationPolicy EVERY_CALL = (toolCall, toolMetadata) -> true;

    private static final ToolCallingManager MAIN_AGENT = ToolCallingManager.builder()
            .unlimitedCallsPerTool()
            .unlimitedTotalToolCalls()
            .toolCallConfirmationPolicy(EVERY_CALL)
            .build();

    private ToolCallingManagers() {
    }

    /**
     * A manager without per-turn tool call limits. Spring AI 2.1 caps a turn at 40 calls per tool and
     * 150 in total and then ends the turn; JavaClaw agents (long-running tasks in particular) had no
     * such cap before, so it stays off.
     */
    public static ToolCallingManager unlimited() {
        return ToolCallingManager.builder()
                .unlimitedCallsPerTool()
                .unlimitedTotalToolCalls()
                .build();
    }

    /**
     * The main agent's manager, shared by its tool loop and by the turn advisor that runs the
     * allowed calls of a resumed turn: no limits, as {@link #unlimited()}, and every call waits for
     * the owner's confirmation ({@link #EVERY_CALL}). Subagents run their own loops, where nobody
     * can confirm, and never use it.
     */
    public static ToolCallingManager mainAgent() {
        return MAIN_AGENT;
    }
}
