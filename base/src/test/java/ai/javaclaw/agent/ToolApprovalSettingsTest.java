package ai.javaclaw.agent;

import ai.javaclaw.ApprovingAgents;
import ai.javaclaw.tools.MainAgentToolCalling;
import ai.javaclaw.tools.ToolApprovalSettings;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springaicommunity.session.turn.TurnService;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The allow and deny lists ({@code agent.approval}) on the main agent wired as the application
 * wires it ({@link ApprovingAgents}), with only the model faked: it calls one tool on new text and
 * then answers with what the tool said.
 */
@ExtendWith(OutputCaptureExtension.class)
class ToolApprovalSettingsTest {

    static final String ARGUMENTS = "{\"city\":\"Paris\"}";
    static final ConversationKey WEB = ConversationKey.web();

    final TestSessionStore store = new TestSessionStore();
    final TurnService turns = new TurnService(store.service);
    final Tools tools = new Tools();
    final List<AgentEvent> events = new ArrayList<>();

    @Test
    void aToolInTheAllowListRunsWithoutAsking() {
        ToolThenAnswerModel model = new ToolThenAnswerModel("weather", ARGUMENTS);
        String sessionId = askInTheWebChat(model, new ToolApprovalSettings(List.of("weather"), List.of()));

        assertThat(tools.weatherRuns).hasValue(1);
        assertThat(events).doesNotHaveAnyElementsOfTypes(AgentEvent.AwaitingApproval.class);
        assertThat(events).contains(new AgentEvent.Token(ToolThenAnswerModel.answerFor("\"sunny\"")));
        assertThat(turns.status(sessionId).isParked()).isFalse();
    }

    @Test
    void aToolInTheDenyListIsRefusedWithoutAskingAndTheModelIsToldSo(CapturedOutput output) {
        ToolThenAnswerModel model = new ToolThenAnswerModel("weather", ARGUMENTS);
        String sessionId = askInTheWebChat(model, new ToolApprovalSettings(List.of(), List.of("weather")));

        assertThat(tools.weatherRuns).hasValue(0);
        assertThat(events).doesNotHaveAnyElementsOfTypes(AgentEvent.AwaitingApproval.class);
        assertThat(model.resultSeen("call-1")).isEqualTo(ToolApprovals.BLOCKED_BY_POLICY_MESSAGE)
                .isEqualTo("This tool is blocked by JavaClaw's settings.");
        assertThat(turns.status(sessionId).isParked()).isFalse();
        assertThat(output).contains("Tool approval: session=" + sessionId + " toolCall=call-1 tool=weather outcome=denied_by_policy");
    }

    @Test
    void anyOtherToolAsks() {
        ToolThenAnswerModel model = new ToolThenAnswerModel("weather", ARGUMENTS);
        String sessionId = askInTheWebChat(model, new ToolApprovalSettings(List.of("forecast"), List.of("alarm")));

        assertThat(tools.weatherRuns).hasValue(0);
        assertThat(events).contains(new AgentEvent.AwaitingApproval(List.of(new PendingToolCall("call-1", "weather", ARGUMENTS, null))));
        assertThat(turns.status(sessionId).isParked()).isTrue();
    }

    @Test
    void aToolInBothListsIsDenied() {
        ToolThenAnswerModel model = new ToolThenAnswerModel("weather", ARGUMENTS);
        askInTheWebChat(model, new ToolApprovalSettings(List.of("weather"), List.of("weather")));

        assertThat(tools.weatherRuns).hasValue(0);
        assertThat(model.resultSeen("call-1")).isEqualTo(ToolApprovals.BLOCKED_BY_POLICY_MESSAGE);
    }

    @Test
    void aScheduledTaskRunsAToolInTheAllowListAndIsStillDeniedAnyOther() {
        ToolApprovalSettings settings = new ToolApprovalSettings(List.of("weather"), List.of());
        AgentRequest task = new AgentRequest(ConversationKey.task("task-1"), SessionKind.TASK, SessionChannel.INTERNAL, "Check");

        Answer allowed = agent(new ToolThenAnswerModel("weather", ARGUMENTS), settings).prompt(task, Answer.class);
        Answer other = agent(new ToolThenAnswerModel("forecast", ARGUMENTS), settings)
                .prompt(new AgentRequest(ConversationKey.task("task-2"), SessionKind.TASK, SessionChannel.INTERNAL, "Check"), Answer.class);

        assertThat(allowed.text()).isEqualTo("Tool said: \"sunny\"");
        assertThat(tools.weatherRuns).hasValue(1);
        assertThat(other.text()).isEqualTo("Tool said: " + ToolApprovals.NO_ONE_TO_ASK_MESSAGE);
        assertThat(tools.forecastRuns).hasValue(0);
    }

    @Test
    void aMessagingChannelRunsAToolInTheAllowListAndIsStillDeniedAnyOther() {
        ToolApprovalSettings settings = new ToolApprovalSettings(List.of("weather"), List.of());

        String allowed = agent(new ToolThenAnswerModel("weather", ARGUMENTS), settings)
                .respondTo(AgentRequest.chat(ConversationKey.telegram(42, null), SessionChannel.TELEGRAM, "Weather?"));
        String other = agent(new ToolThenAnswerModel("forecast", ARGUMENTS), settings)
                .respondTo(AgentRequest.chat(ConversationKey.telegram(43, null), SessionChannel.TELEGRAM, "Forecast?"));

        assertThat(allowed).isEqualTo(ToolThenAnswerModel.answerFor("\"sunny\""));
        assertThat(tools.weatherRuns).hasValue(1);
        assertThat(other).isEqualTo(ToolThenAnswerModel.answerFor(ToolApprovals.NO_ONE_TO_ASK_MESSAGE));
        assertThat(tools.forecastRuns).hasValue(0);
    }

    @Test
    void anUnknownNameInEitherListIsWarnedAboutAtStartup(CapturedOutput output) {
        MainAgentToolCalling toolCalling = new MainAgentToolCalling(
                new ToolApprovalSettings(List.of("weather", "Raed"), List.of("Wirte", "forecast")), store.grants, store.toolApprovals);

        assertThat(toolCalling.checkToolNames(List.of("weather", "forecast", "Read", "Write"))).containsExactly("Raed", "Wirte");
        assertThat(output).contains("agent.approval names the tool 'Raed'").contains("agent.approval names the tool 'Wirte'")
                .doesNotContain("tool 'weather'").doesNotContain("tool 'forecast'");
    }

    @Test
    void aToolOfASourceThatIsSwitchedOffIsNotWarnedAbout(CapturedOutput output) {
        // Tool search is off here: its tool is not registered, but its class is listed as optional
        MainAgentToolCalling toolCalling = new MainAgentToolCalling(
                new ToolApprovalSettings(List.of("toolSearchTool"), List.of()), store.grants, store.toolApprovals);

        assertThat(toolCalling.checkToolNames(List.of("Read"))).isEmpty();
        assertThat(output).doesNotContain("agent.approval names the tool");
    }

    record Answer(String text) {}

    private String askInTheWebChat(ToolThenAnswerModel model, ToolApprovalSettings settings) {
        String sessionId = store.chatSessions.create(WEB, SessionKind.CHAT, SessionChannel.WEB, "Weather");
        agent(model, settings).respondTo(AgentRequest.chat(WEB, sessionId, SessionChannel.WEB, "Weather in Paris?").askingTheOwner(),
                events::add);
        return sessionId;
    }

    private DefaultAgent agent(ToolThenAnswerModel model, ToolApprovalSettings settings) {
        return ApprovingAgents.agent(model, store.service, store.chatSessions, settings, tools);
    }

    static class Tools {
        final AtomicInteger weatherRuns = new AtomicInteger();
        final AtomicInteger forecastRuns = new AtomicInteger();

        @Tool(description = "Current weather for a city")
        String weather(String city) {
            weatherRuns.incrementAndGet();
            return "sunny";
        }

        @Tool(description = "Tomorrow's weather for a city")
        String forecast(String city) {
            forecastRuns.incrementAndGet();
            return "rainy";
        }
    }
}
