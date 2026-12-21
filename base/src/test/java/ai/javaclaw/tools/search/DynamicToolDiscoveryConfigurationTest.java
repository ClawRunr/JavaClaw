package ai.javaclaw.tools.search;

import ai.javaclaw.ApprovingAgents;
import ai.javaclaw.agent.AgentEvent;
import ai.javaclaw.agent.AgentRequest;
import ai.javaclaw.agent.ChatSessions;
import ai.javaclaw.agent.ConversationKey;
import ai.javaclaw.agent.DefaultAgent;
import ai.javaclaw.agent.PendingToolCall;
import ai.javaclaw.agent.SessionChannel;
import ai.javaclaw.agent.SessionKind;
import ai.javaclaw.agent.ToolApprovals;
import ai.javaclaw.agent.ToolGrants;
import ai.javaclaw.agent.ToolThenAnswerModel;
import ai.javaclaw.tools.PolicyToolCallingManager;
import ai.javaclaw.tools.ToolApprovalSettings;
import org.junit.jupiter.api.Test;
import org.springaicommunity.session.turn.TurnService;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.session.DefaultSessionService;
import org.springframework.ai.session.InMemorySessionRepository;
import org.springframework.ai.session.SessionService;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.chat.client.advisor.toolsearch.ToolSearchToolCallingAdvisor;
import org.springframework.ai.tool.toolsearch.ToolIndex;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

class DynamicToolDiscoveryConfigurationTest {

    private final InMemorySessionRepository repository = InMemorySessionRepository.builder().build();
    private final SessionService sessions = DefaultSessionService.builder().sessionRepository(repository).build();

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withUserConfiguration(DynamicToolDiscoveryConfiguration.class)
            .withBean(ToolCallingManager.class, () -> {
                ToolGrants grants = ApprovingAgents.grants();
                return new PolicyToolCallingManager(ToolApprovalSettings.askForEveryTool(), grants,
                        new ToolApprovals(sessions, new TurnService(sessions), grants));
            });

    @Test
    void whenPropertyIsMissing_defaultsToEnabled() {
        contextRunner
                .run(context -> {
                    assertThat(context).hasSingleBean(ToolIndex.class);
                    assertThat(context).hasSingleBean(ToolSearchToolCallingAdvisor.class);
                    assertThat(context.getBean(DynamicToolDiscoveryProperties.class).enabled()).isTrue();
                });
    }

    @Test
    void whenEnabled_registersToolIndexAndAdvisor() {
        contextRunner
                .withPropertyValues(
                        "javaclaw.tools.dynamic-discovery.enabled=true",
                        "javaclaw.tools.dynamic-discovery.max-results=7",
                        "javaclaw.tools.dynamic-discovery.lucene-min-score-threshold=0.0"
                )
                .run(context -> {
                    assertThat(context).hasSingleBean(ToolIndex.class);
                    assertThat(context).hasSingleBean(ToolSearchToolCallingAdvisor.class);
                    assertThat(context.getBean(DynamicToolDiscoveryProperties.class).enabled()).isTrue();
                });
    }

    @Test
    void whenDisabled_stillDefinesToolIndexAndAdvisor() {
        // A native image decides when it is built which beans exist; the main agent uses them only when on
        contextRunner
                .withPropertyValues("javaclaw.tools.dynamic-discovery.enabled=false")
                .run(context -> {
                    assertThat(context).hasSingleBean(ToolIndex.class);
                    assertThat(context).hasSingleBean(ToolSearchToolCallingAdvisor.class);
                });
    }

    @Test
    void withToolSearchOnAToolCallStillWaitsForTheOwnerInsteadOfRunning() {
        contextRunner
                .withPropertyValues("javaclaw.tools.dynamic-discovery.enabled=true")
                .run(context -> {
                    ChatSessions chatSessions = new ChatSessions(sessions, repository);
                    WeatherTools tools = new WeatherTools();
                    DefaultAgent agent = ApprovingAgents.agent(new ToolThenAnswerModel("weather", "{\"city\":\"Paris\"}"),
                            sessions, chatSessions, ToolApprovalSettings.askForEveryTool(),
                            _ -> context.getBean(ToolSearchToolCallingAdvisor.class), tools);
                    String sessionId = chatSessions.create(ConversationKey.web(), SessionKind.CHAT, SessionChannel.WEB, "Weather");
                    List<AgentEvent> events = new ArrayList<>();

                    agent.respondTo(AgentRequest.chat(ConversationKey.web(), sessionId, SessionChannel.WEB, "Weather in Paris?")
                            .askingTheOwner(), events::add);

                    assertThat(tools.runs).hasValue(0);
                    assertThat(events).contains(new AgentEvent.AwaitingApproval(List.of(
                            new PendingToolCall("call-1", "weather", "{\"city\":\"Paris\"}", null)), false));
                    assertThat(new TurnService(sessions).status(sessionId).isParked()).isTrue();
                });
    }

    static class WeatherTools {
        final AtomicInteger runs = new AtomicInteger();

        @Tool(description = "Current weather for a city")
        String weather(String city) {
            runs.incrementAndGet();
            return "sunny";
        }
    }
}
