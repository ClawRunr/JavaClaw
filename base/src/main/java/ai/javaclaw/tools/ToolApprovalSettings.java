package ai.javaclaw.tools;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Which tools of the main agent run without the owner's confirmation and which never run, under
 * {@code agent.approval} in {@code application.yaml}. Every other tool asks, unless the owner
 * granted it ({@code ToolGrants}); {@link MainAgentToolCalling} decides in which order.
 *
 * @param allow tool names that run without asking
 * @param deny  tool names that never run; a name in both lists is denied
 */
@ConfigurationProperties(prefix = "agent.approval")
public record ToolApprovalSettings(List<String> allow, List<String> deny) {

    public ToolApprovalSettings {
        allow = allow == null ? List.of() : List.copyOf(allow);
        deny = deny == null ? List.of() : List.copyOf(deny);
    }

    /** Every tool asks. */
    public static ToolApprovalSettings askForEveryTool() {
        return new ToolApprovalSettings(List.of(), List.of());
    }

    /** Whether the tool is in the deny list. */
    public boolean denies(String toolName) {
        return deny.contains(toolName);
    }

    /** Whether the tool is in the allow list. */
    public boolean allows(String toolName) {
        return allow.contains(toolName);
    }

    /** Every name in either list. */
    Set<String> names() {
        return Set.copyOf(Stream.concat(allow.stream(), deny.stream()).toList());
    }
}
