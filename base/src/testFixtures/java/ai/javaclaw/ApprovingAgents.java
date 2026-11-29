package ai.javaclaw;

import ai.javaclaw.agent.ChatSessions;
import ai.javaclaw.agent.DefaultAgent;
import ai.javaclaw.agent.NoOneToAskAdvisor;
import ai.javaclaw.agent.SessionTitles;
import ai.javaclaw.agent.SessionTurns;
import ai.javaclaw.agent.ToolApprovals;
import ai.javaclaw.llm.ChatClientRegistry;
import ai.javaclaw.tools.ToolCallingManagers;
import org.springaicommunity.session.turn.TurnService;
import org.springaicommunity.session.turn.advisor.TurnAdvisors;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.ToolCallingAdvisor;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.session.SessionService;
import org.springframework.ai.tool.ToolCallback;

import java.lang.reflect.Proxy;
import java.util.List;

/**
 * The main agent with tool approval, wired as {@code MainChatClientProvider} wires it: the tool
 * loop and the turn advisors on the shared main-agent tool-calling manager, and the
 * {@link NoOneToAskAdvisor} outside them. Only the model and the tools are the test's. Sessions get
 * no titles: the registry has no model to write them.
 *
 * <p>In the base package, like {@code MainChatClientProvider}, which belongs to no module: it uses
 * the agent and the tools modules alike.
 */
public final class ApprovingAgents {

    private ApprovingAgents() {
    }

    /** @param tools objects with {@code @Tool} methods */
    public static DefaultAgent agent(ChatModel model, SessionService sessionService, ChatSessions chatSessions, Object... tools) {
        return agent(ChatClient.builder(model).defaultTools(tools), sessionService, chatSessions);
    }

    public static DefaultAgent agent(ChatModel model, SessionService sessionService, ChatSessions chatSessions,
                                     List<ToolCallback> tools) {
        return agent(ChatClient.builder(model).defaultToolCallbacks(tools), sessionService, chatSessions);
    }

    /**
     * With the given tool loop instead of a plain {@link ToolCallingAdvisor} on the main-agent
     * manager: the tool search advisor, say, as {@code MainChatClientProvider} uses it when it is on.
     *
     * @param tools objects with {@code @Tool} methods
     */
    public static DefaultAgent agent(ChatModel model, SessionService sessionService, ChatSessions chatSessions,
                                     ToolCallingAdvisor toolLoop, Object... tools) {
        return agent(ChatClient.builder(model).defaultTools(tools), sessionService, chatSessions, toolLoop);
    }

    private static DefaultAgent agent(ChatClient.Builder builder, SessionService sessionService, ChatSessions chatSessions) {
        return agent(builder, sessionService, chatSessions,
                ToolCallingAdvisor.builder().toolCallingManager(ToolCallingManagers.mainAgent()).build());
    }

    private static DefaultAgent agent(ChatClient.Builder builder, SessionService sessionService, ChatSessions chatSessions,
                                      ToolCallingAdvisor toolLoop) {
        TurnService turns = new TurnService(sessionService);
        ToolApprovals approvals = new ToolApprovals(sessionService, turns);
        ChatClient chatClient = builder
                .defaultAdvisors(toolLoop)
                .defaultAdvisors(TurnAdvisors.builder(sessionService)
                        .toolCallingManager(ToolCallingManagers.mainAgent())
                        .build())
                .defaultAdvisors(new NoOneToAskAdvisor(approvals))
                .build();
        ChatClientRegistry noModels = (ChatClientRegistry) Proxy.newProxyInstance(ChatClientRegistry.class.getClassLoader(),
                new Class<?>[]{ChatClientRegistry.class}, (proxy, method, args) -> null);
        return new DefaultAgent(chatClient, chatSessions, new SessionTitles(chatSessions, noModels, _ -> {}),
                approvals, new SessionTurns(turns));
    }
}
