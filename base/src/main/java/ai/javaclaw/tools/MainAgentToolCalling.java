package ai.javaclaw.tools;

import ai.javaclaw.agent.ToolApprovals;
import ai.javaclaw.agent.ToolGrants;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/**
 * The main agent's tool calling, shared by its tool loop (the plain one or tool search's) and the
 * turn advisors that run the allowed calls of a resumed turn: one {@link ToolCallingManager} with
 * the {@link ToolApprovalSettings} applied.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(ToolApprovalSettings.class)
public class MainAgentToolCalling {

    private final ToolCallingManager toolCallingManager;

    public MainAgentToolCalling(ToolApprovalSettings settings, ToolGrants grants, ToolApprovals approvals) {
        this.toolCallingManager = new PolicyToolCallingManager(settings, grants, approvals);
    }

    /**
     * The main agent's manager, which decides each call in this order: the deny list, a deny grant,
     * an allow grant, the allow list, and otherwise asks.
     */
    public ToolCallingManager toolCallingManager() {
        return toolCallingManager;
    }
}
