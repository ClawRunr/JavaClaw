package ai.javaclaw;

import ai.javaclaw.agent.ChatSessions;
import ai.javaclaw.agent.DefaultAgent;
import ai.javaclaw.agent.NoOneToAskAdvisor;
import ai.javaclaw.agent.SessionTitles;
import ai.javaclaw.agent.SessionTurns;
import ai.javaclaw.agent.ToolApprovals;
import ai.javaclaw.llm.ChatClientRegistry;
import ai.javaclaw.tools.MainAgentToolCalling;
import ai.javaclaw.tools.ToolApprovalSettings;
import org.springaicommunity.session.turn.TurnService;
import org.springaicommunity.session.turn.advisor.TurnAdvisors;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.ToolCallingAdvisor;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.session.SessionService;
import org.springframework.ai.tool.ToolCallback;

import java.lang.reflect.Proxy;
import java.util.List;
import java.util.function.Function;

/**
 * The main agent with tool approval, wired as {@code MainChatClientProvider} wires it: the tool
 * loop and the turn advisors on the main agent's manager ({@link MainAgentToolCalling}), and the
 * {@link NoOneToAskAdvisor} outside them. Only the model, the tools and the approval settings are
 * the test's; without settings, every tool asks. Sessions get no titles: the registry has no model
 * to write them.
 *
 * <p>In the base package, like {@code MainChatClientProvider}, which belongs to no module: it uses
 * the agent and the tools modules alike.
 */
public final class ApprovingAgents {

    private ApprovingAgents() {
    }

    /** @param tools objects with {@code @Tool} methods */
    public static DefaultAgent agent(ChatModel model, SessionService sessionService, ChatSessions chatSessions, Object... tools) {
        return agent(model, sessionService, chatSessions, ToolApprovalSettings.askForEveryTool(), tools);
    }

    /** @param tools objects with {@code @Tool} methods */
    public static DefaultAgent agent(ChatModel model, SessionService sessionService, ChatSessions chatSessions,
                                     ToolApprovalSettings settings, Object... tools) {
        return agent(ChatClient.builder(model).defaultTools(tools), sessionService, chatSessions, settings, null);
    }

    public static DefaultAgent agent(ChatModel model, SessionService sessionService, ChatSessions chatSessions,
                                     List<ToolCallback> tools) {
        return agent(ChatClient.builder(model).defaultToolCallbacks(tools), sessionService, chatSessions,
                ToolApprovalSettings.askForEveryTool(), null);
    }

    /**
     * With another tool loop than a plain {@link ToolCallingAdvisor} on the main agent's manager: the
     * tool search advisor, say, as {@code MainChatClientProvider} uses it when it is on.
     *
     * @param toolLoop the tool loop, given the main agent's tool calling
     * @param tools    objects with {@code @Tool} methods
     */
    public static DefaultAgent agent(ChatModel model, SessionService sessionService, ChatSessions chatSessions,
                                     ToolApprovalSettings settings, Function<MainAgentToolCalling, ToolCallingAdvisor> toolLoop,
                                     Object... tools) {
        return agent(ChatClient.builder(model).defaultTools(tools), sessionService, chatSessions, settings, toolLoop);
    }

    private static DefaultAgent agent(ChatClient.Builder builder, SessionService sessionService, ChatSessions chatSessions,
                                      ToolApprovalSettings settings, Function<MainAgentToolCalling, ToolCallingAdvisor> toolLoop) {
        TurnService turns = new TurnService(sessionService);
        ToolApprovals approvals = new ToolApprovals(sessionService, turns);
        MainAgentToolCalling toolCalling = new MainAgentToolCalling(settings, approvals);
        ChatClient chatClient = builder
                .defaultAdvisors(toolLoop != null
                        ? toolLoop.apply(toolCalling)
                        : ToolCallingAdvisor.builder().toolCallingManager(toolCalling.toolCallingManager()).build())
                .defaultAdvisors(TurnAdvisors.builder(sessionService)
                        .toolCallingManager(toolCalling.toolCallingManager())
                        .sessionIdInToolContext(true)
                        .build())
                .defaultAdvisors(new NoOneToAskAdvisor(approvals))
                .build();
        ChatClientRegistry noModels = (ChatClientRegistry) Proxy.newProxyInstance(ChatClientRegistry.class.getClassLoader(),
                new Class<?>[]{ChatClientRegistry.class}, (proxy, method, args) -> null);
        return new DefaultAgent(chatClient, chatSessions, new SessionTitles(chatSessions, noModels, _ -> {}),
                approvals, new SessionTurns(turns));
    }
}
