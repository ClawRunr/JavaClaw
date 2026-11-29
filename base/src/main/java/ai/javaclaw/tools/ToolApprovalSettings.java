package ai.javaclaw.tools;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Which tools of the main agent run without the owner's confirmation and which never run, under
 * {@code agent.approval} in {@code application.yaml}. Every other tool asks.
 *
 * @param allow tool names that run without asking
 * @param deny  tool names that never run; a name in both lists is denied
 */
@ConfigurationProperties(prefix = "agent.approval")
public record ToolApprovalSettings(List<String> allow, List<String> deny) {

    /** What a call of a tool gets. */
    public enum Decision {
        /** Refused without asking. */
        DENY,
        /** Runs without asking. */
        ALLOW,
        /** Waits for the owner's confirmation. */
        ASK
    }

    public ToolApprovalSettings {
        allow = allow == null ? List.of() : List.copyOf(allow);
        deny = deny == null ? List.of() : List.copyOf(deny);
    }

    /** Every tool asks. */
    public static ToolApprovalSettings askForEveryTool() {
        return new ToolApprovalSettings(List.of(), List.of());
    }

    /** In this order: a tool in {@code deny} is refused, one in {@code allow} runs, any other asks. */
    public Decision decide(String toolName) {
        if (deny.contains(toolName)) {
            return Decision.DENY;
        }
        return allow.contains(toolName) ? Decision.ALLOW : Decision.ASK;
    }

    /** Every name in either list. */
    Set<String> names() {
        return Set.copyOf(Stream.concat(allow.stream(), deny.stream()).toList());
    }
}
