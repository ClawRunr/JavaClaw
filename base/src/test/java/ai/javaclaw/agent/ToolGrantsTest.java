package ai.javaclaw.agent;

import ai.javaclaw.ApprovingAgents;
import ai.javaclaw.tools.MainAgentToolCalling;
import ai.javaclaw.tools.ToolApprovalSettings;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springaicommunity.session.turn.TurnService;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import reactor.core.publisher.Flux;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * "Always allow" and "Always deny": grants that decide every later call of a tool, everywhere, on
 * the main agent wired as the application wires it ({@link ApprovingAgents}). Only the model is
 * faked: it calls the weather tool on new text, then answers with what the tool said.
 */
@ExtendWith(OutputCaptureExtension.class)
class ToolGrantsTest {

    static final String ARGUMENTS = "{\"city\":\"Paris\"}";
    static final ConversationKey WEB = ConversationKey.web();

    final TestSessionStore store = new TestSessionStore();
    final TurnService turns = new TurnService(store.service);
    final ToolGrants grants = store.grants;
    final Tools tools = new Tools();
    final List<AgentEvent> events = new ArrayList<>();

    @Test
    void alwaysAllowRunsThisCallAndEveryLaterOneWithoutAskingEverywhere(CapturedOutput output) {
        DefaultAgent agent = agent(ToolApprovalSettings.askForEveryTool());
        String first = askInTheWebChat(agent);
        assertThat(events).contains(new AgentEvent.AwaitingApproval(List.of(new PendingToolCall("call-1", "weather", ARGUMENTS, null)), true));

        events.clear();
        agent.decide(WEB, first, "call-1", ToolDecision.ALLOW_ALWAYS, true, events::add);

        assertThat(tools.runs).hasValue(1);
        assertThat(events).first().isEqualTo(new AgentEvent.Decided("call-1", "weather", ToolApprovalOutcome.ALLOWED_ALWAYS, true));
        assertThat(stored("weather")).hasValueSatisfying(grant -> {
            assertThat(grant.effect()).isEqualTo(ToolGrants.Effect.ALLOW);
            assertThat(grant.useCount()).as("the call that created it is not a use").isZero();
        });

        // Later calls run without asking: in the web chat, a messaging channel and a scheduled task
        events.clear();
        String second = askInTheWebChat(agent);
        assertThat(events).doesNotHaveAnyElementsOfTypes(AgentEvent.AwaitingApproval.class);
        assertThat(turns.status(second).isParked()).isFalse();
        agent.respondTo(AgentRequest.chat(ConversationKey.telegram(42, null), SessionChannel.TELEGRAM, "Weather?"));
        agent.prompt(new AgentRequest(ConversationKey.task("task-1"), SessionKind.TASK, SessionChannel.INTERNAL, "Weather"), Answer.class);

        assertThat(tools.runs).hasValue(4);
        assertThat(stored("weather")).hasValueSatisfying(grant -> {
            assertThat(grant.useCount()).isEqualTo(3);
            assertThat(grant.lastUsedAt()).isNotNull();
        });
        assertThat(output).contains("session=" + first + " toolCall=call-1 tool=weather outcome=allowed_always")
                .contains("session=" + second + " toolCall=call-2 tool=weather outcome=allowed_by_grant");
    }

    @Test
    void alwaysDenyRefusesThisCallAndEveryLaterOneWithoutAsking(CapturedOutput output) {
        ToolThenAnswerModel model = new ToolThenAnswerModel("weather", ARGUMENTS);
        DefaultAgent agent = agent(model, ToolApprovalSettings.askForEveryTool());
        String first = askInTheWebChat(agent);

        agent.decide(WEB, first, "call-1", ToolDecision.DENY_ALWAYS, true, events::add);

        assertThat(tools.runs).hasValue(0);
        assertThat(model.resultSeen("call-1")).isEqualTo(ToolApprovals.DENY_MESSAGE);
        events.clear();
        String second = askInTheWebChat(agent);
        assertThat(events).doesNotHaveAnyElementsOfTypes(AgentEvent.AwaitingApproval.class);
        assertThat(model.resultSeen("call-2")).isEqualTo(ToolApprovals.BLOCKED_BY_POLICY_MESSAGE);
        assertThat(tools.runs).hasValue(0);
        assertThat(stored("weather")).hasValueSatisfying(grant -> assertThat(grant.useCount()).isEqualTo(1));
        assertThat(output).contains("session=" + first + " toolCall=call-1 tool=weather outcome=denied_always")
                .contains("session=" + second + " toolCall=call-2 tool=weather outcome=denied_by_grant");
    }

    @Test
    void theDenyListBeatsAnAllowGrant() {
        grants.grant("weather", ToolGrants.Effect.ALLOW);
        ToolThenAnswerModel model = new ToolThenAnswerModel("weather", ARGUMENTS);

        askInTheWebChat(agent(model, new ToolApprovalSettings(List.of(), List.of("weather"))));

        assertThat(tools.runs).hasValue(0);
        assertThat(model.resultSeen("call-1")).isEqualTo(ToolApprovals.BLOCKED_BY_POLICY_MESSAGE);
    }

    @Test
    void aDenyGrantBeatsTheAllowList() {
        grants.grant("weather", ToolGrants.Effect.DENY);
        ToolThenAnswerModel model = new ToolThenAnswerModel("weather", ARGUMENTS);

        askInTheWebChat(agent(model, new ToolApprovalSettings(List.of("weather"), List.of())));

        assertThat(tools.runs).hasValue(0);
        assertThat(model.resultSeen("call-1")).isEqualTo(ToolApprovals.BLOCKED_BY_POLICY_MESSAGE);
    }

    @Test
    void aNewGrantForAToolRevokesTheOldOne() {
        ToolGrants.Grant allow = grants.grant("weather", ToolGrants.Effect.ALLOW);

        ToolGrants.Grant deny = grants.grant("weather", ToolGrants.Effect.DENY);

        assertThat(grants.active()).containsExactly(deny);
        assertThat(grants.revoke(allow.id())).as("already revoked").isFalse();
    }

    @Test
    void aGrantReadsBackAsItWasReturnedWhenTheClockHasNanoseconds() {
        // Linux clocks have nanoseconds; the TIMESTAMP column keeps microseconds
        Clock nanoseconds = Clock.fixed(Instant.parse("2026-11-29T10:15:30.123456789Z"), ZoneOffset.UTC);
        ToolGrants grants = new ToolGrants(org.h2.jdbcx.JdbcConnectionPool.create(
                "jdbc:h2:mem:grants-" + java.util.UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", ""), nanoseconds);

        ToolGrants.Grant grant = grants.grant("weather", ToolGrants.Effect.ALLOW);
        grants.used(grant.id());

        assertThat(grant.createdAt()).isEqualTo(Instant.parse("2026-11-29T10:15:30.123Z"));
        assertThat(grants.active()).singleElement().satisfies(stored -> {
            assertThat(stored.createdAt()).isEqualTo(grant.createdAt());
            assertThat(stored.lastUsedAt()).isEqualTo(grant.createdAt());
        });
    }

    @Test
    void whenTheNewGrantCannotBeStoredTheOldOneStaysActive() {
        RecordingDataSource database = new RecordingDataSource();
        ToolGrants grants = new ToolGrants(database.dataSource);
        ToolGrants.Grant allow = grants.grant("weather", ToolGrants.Effect.ALLOW);
        database.failing = sql -> sql.startsWith("INSERT INTO tool_grant");

        assertThatThrownBy(() -> grants.grant("weather", ToolGrants.Effect.DENY)).isInstanceOf(RuntimeException.class);

        database.failing = _ -> false;
        assertThat(grants.active("weather")).contains(allow);
        assertThat(new ToolGrants(database.dataSource).active()).as("as stored")
                .extracting(ToolGrants.Grant::id).containsExactly(allow.id());
    }

    @Test
    void decidingToolCallsDoesNotReadTheGrantsFromTheDatabase() {
        RecordingDataSource database = new RecordingDataSource();
        ToolGrants grants = new ToolGrants(database.dataSource);
        grants.grant("weather", ToolGrants.Effect.ALLOW);
        DefaultAgent agent = ApprovingAgents.agent(new ToolThenAnswerModel("weather", ARGUMENTS), store.service, store.chatSessions,
                ToolApprovalSettings.askForEveryTool(), grants, tools);
        database.statements.clear();

        askInTheWebChat(agent);
        askInTheWebChat(agent);

        assertThat(tools.runs).hasValue(2);
        assertThat(database.on("tool_grant")).as("only the uses are written").allMatch(sql -> sql.startsWith("UPDATE tool_grant SET last_used_at"))
                .hasSize(2);
    }

    @Test
    void aGrantOrARevokeTakesEffectOnTheNextCall() {
        DefaultAgent agent = agent(ToolApprovalSettings.askForEveryTool());
        assertThat(turns.status(askInTheWebChat(agent)).isParked()).isTrue();

        ToolGrants.Grant allow = grants.grant("weather", ToolGrants.Effect.ALLOW);
        assertThat(turns.status(askInTheWebChat(agent)).isParked()).isFalse();
        assertThat(tools.runs).hasValue(1);

        grants.revoke(allow.id());
        assertThat(turns.status(askInTheWebChat(agent)).isParked()).isTrue();
        assertThat(tools.runs).hasValue(1);
    }

    @Test
    void revokingAGrantMakesTheToolAskAgain() {
        ToolGrants.Grant allow = grants.grant("weather", ToolGrants.Effect.ALLOW);

        assertThat(grants.revoke(allow.id())).isTrue();
        String sessionId = askInTheWebChat(agent(ToolApprovalSettings.askForEveryTool()));

        assertThat(tools.runs).hasValue(0);
        assertThat(turns.status(sessionId).isParked()).isTrue();
        assertThat(grants.active()).isEmpty();
    }

    @Test
    void alwaysAllowOnOneOfTwoWaitingCallsOfTheSameToolDecidesBoth() {
        DefaultAgent agent = agent(new TwoWeatherCallsModel(), ToolApprovalSettings.askForEveryTool());
        String sessionId = askInTheWebChat(agent);
        events.clear();

        agent.decide(WEB, sessionId, "call-a", ToolDecision.ALLOW_ALWAYS, true, events::add);

        assertThat(events).startsWith(
                new AgentEvent.Decided("call-a", "weather", ToolApprovalOutcome.ALLOWED_ALWAYS, true),
                new AgentEvent.Decided("call-b", "weather", ToolApprovalOutcome.ALLOWED_BY_GRANT, true));
        assertThat(tools.runs).hasValue(2);
        assertThat(turns.status(sessionId).isParked()).isFalse();
        assertThat(stored("weather")).hasValueSatisfying(grant -> assertThat(grant.useCount()).isEqualTo(1));
    }

    @Test
    void whereALastingDecisionCannotBeMadeItIsNotOfferedAndIsRefused() {
        DefaultAgent agent = agent(ToolApprovalSettings.askForEveryTool());
        String sessionId = store.chatSessions.create(WEB, SessionKind.CHAT, SessionChannel.WEB, "Weather");
        agent.respondTo(AgentRequest.chat(WEB, sessionId, SessionChannel.WEB, "Weather in Paris?").askingTheOwner(), events::add);

        assertThat(events).contains(new AgentEvent.AwaitingApproval(List.of(new PendingToolCall("call-1", "weather", ARGUMENTS, null)), false));
        assertThatThrownBy(() -> agent.decide(WEB, sessionId, "call-1", ToolDecision.ALLOW_ALWAYS, false, events::add))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> agent.decide(WEB, sessionId, "call-1", ToolDecision.DENY_ALWAYS, false, events::add))
                .isInstanceOf(IllegalArgumentException.class);

        assertThat(grants.active()).isEmpty();
        assertThat(turns.status(sessionId).isParked()).isTrue();
        assertThat(tools.runs).hasValue(0);
    }

    @Test
    void aGrantForAToolTheMainAgentDoesNotHaveIsWarnedAboutAtStartup(CapturedOutput output) {
        grants.grant("weathr", ToolGrants.Effect.DENY);
        grants.grant("weather", ToolGrants.Effect.ALLOW);
        MainAgentToolCalling toolCalling = new MainAgentToolCalling(ToolApprovalSettings.askForEveryTool(), grants, store.toolApprovals);

        assertThat(toolCalling.checkToolNames(List.of("weather"))).containsExactly("weathr");
        assertThat(output).contains("A tool permission grant is for the tool 'weathr'").doesNotContain("for the tool 'weather'");
    }

    /** The tool's active grant as stored, with its uses as they are now. */
    private java.util.Optional<ToolGrants.Grant> stored(String tool) {
        return grants.active().stream().filter(grant -> grant.tool().equals(tool)).findFirst();
    }

    record Answer(String text) {}

    private String askInTheWebChat(DefaultAgent agent) {
        String sessionId = store.chatSessions.create(WEB, SessionKind.CHAT, SessionChannel.WEB, null);
        agent.respondTo(AgentRequest.chat(WEB, sessionId, SessionChannel.WEB, "Weather in Paris?").askingTheOwnerForGrants(), events::add);
        return sessionId;
    }

    private DefaultAgent agent(ToolApprovalSettings settings) {
        return agent(new ToolThenAnswerModel("weather", ARGUMENTS), settings);
    }

    private DefaultAgent agent(ChatModel model, ToolApprovalSettings settings) {
        return ApprovingAgents.agent(model, store.service, store.chatSessions, settings, grants, tools);
    }

    static class Tools {
        final AtomicInteger runs = new AtomicInteger();

        @Tool(description = "Current weather for a city")
        String weather(String city) {
            runs.incrementAndGet();
            return "sunny";
        }
    }

    /** Asks for the weather in two cities in one reply, then answers once both results are in. */
    static class TwoWeatherCallsModel implements ChatModel {

        @Override
        public ChatResponse call(Prompt prompt) {
            if (prompt.getInstructions().getLast() instanceof ToolResponseMessage) {
                return new ChatResponse(List.of(new Generation(new AssistantMessage("{\"text\":\"Both sunny\"}"))));
            }
            AssistantMessage calls = AssistantMessage.builder()
                    .content("")
                    .toolCalls(List.of(
                            new AssistantMessage.ToolCall("call-a", "function", "weather", "{\"city\":\"Paris\"}"),
                            new AssistantMessage.ToolCall("call-b", "function", "weather", "{\"city\":\"Rome\"}")))
                    .build();
            return new ChatResponse(List.of(new Generation(calls)));
        }

        @Override
        public Flux<ChatResponse> stream(Prompt prompt) {
            return Flux.just(call(prompt));
        }

        @Override
        public ChatOptions getOptions() {
            return ToolCallingChatOptions.builder().build();
        }
    }
}
