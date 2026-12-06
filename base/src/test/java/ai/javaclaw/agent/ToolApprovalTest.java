package ai.javaclaw.agent;

import ai.javaclaw.ApprovingAgents;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springaicommunity.session.turn.TurnService;
import org.springaicommunity.session.turn.advisor.TurnStatusAdvisor;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tool approval end to end: {@link DefaultAgent} on a real {@code ChatClient}, tool loop and turn
 * advisors, wired as the application wires them ({@link ApprovingAgents}), on the JDBC session
 * store. Only the model is faked: it asks for the weather tool on new text and then answers with
 * what the tool said.
 */
@ExtendWith(OutputCaptureExtension.class)
class ToolApprovalTest {

    static final String ARGUMENTS = "{\"city\":\"Paris\"}";
    static final ConversationKey WEB = ConversationKey.web();

    final TestSessionStore store = new TestSessionStore();
    final TurnService turns = new TurnService(store.service);
    /** Reads what the session waits on; the agent's own instance keeps the same session log. */
    final ToolApprovals approvals = new ToolApprovals(store.service, turns, store.grants);
    final ToolThenAnswerModel model = new ToolThenAnswerModel("weather", ARGUMENTS);
    final WeatherTools tools = new WeatherTools();
    final DefaultAgent agent = ApprovingAgents.agent(model, store.service, store.chatSessions, tools);
    final String sessionId = store.chatSessions.create(WEB, SessionKind.CHAT, SessionChannel.WEB, "Weather");
    final List<AgentEvent> events = new ArrayList<>();

    @Test
    void aToolCallParksTheTurnUntilTheOwnerDecides() {
        ask("Weather in Paris?");

        assertThat(events).containsExactly(
                new AgentEvent.ToolCall("call-1", "weather", ARGUMENTS),
                new AgentEvent.AwaitingApproval(List.of(new PendingToolCall("call-1", "weather", ARGUMENTS, null)), false),
                new AgentEvent.Done());
        assertThat(tools.runs).hasValue(0);
        assertThat(turns.status(sessionId).isParked()).isTrue();
        assertThat(approvals.pending(sessionId)).containsExactly(new PendingToolCall("call-1", "weather", ARGUMENTS, null));
    }

    @Test
    void allowRunsTheCallOnceAndTheAnswerGoesOn(CapturedOutput output) {
        ask("Weather in Paris?");
        events.clear();

        agent.decide(WEB, sessionId, "call-1", ToolDecision.ALLOW_ONCE, false, events::add);

        assertThat(tools.runs).hasValue(1);
        assertThat(events).containsExactly(
                new AgentEvent.Decided("call-1", "weather", ToolApprovalOutcome.ALLOWED, true),
                new AgentEvent.ToolResult("call-1", "weather", "\"sunny\""),
                new AgentEvent.Token(ToolThenAnswerModel.answerFor("\"sunny\"")),
                new AgentEvent.Done());
        assertThat(turns.status(sessionId).isParked()).isFalse();
        assertThat(store.service.getMessages(sessionId).getLast().getText()).isEqualTo(ToolThenAnswerModel.answerFor("\"sunny\""));
        assertThat(output).contains("Tool approval: session=" + sessionId + " toolCall=call-1 tool=weather outcome=allowed");
        assertThat(output.getAll().lines().filter(line -> line.contains("Tool approval:"))).noneMatch(line -> line.contains("Paris"));
    }

    @Test
    void denyDoesNotRunTheCallAndTheModelIsToldSo(CapturedOutput output) {
        ask("Weather in Paris?");
        events.clear();

        agent.decide(WEB, sessionId, "call-1", ToolDecision.DENY_ONCE, false, events::add);

        assertThat(tools.runs).hasValue(0);
        assertThat(model.resultSeen("call-1")).isEqualTo(ToolApprovals.DENY_MESSAGE)
                .isEqualTo("The user did not approve this action. Do not call it again for this request.");
        assertThat(events).first().isEqualTo(new AgentEvent.Decided("call-1", "weather", ToolApprovalOutcome.DENIED, true));
        assertThat(events).last().isEqualTo(new AgentEvent.Done());
        assertThat(turns.status(sessionId).isParked()).isFalse();
        assertThat(output).contains("toolCall=call-1 tool=weather outcome=denied");
    }

    @Test
    void aSecondDecisionOnTheSameCallHasNoEffect() {
        ask("Weather in Paris?");
        agent.decide(WEB, sessionId, "call-1", ToolDecision.ALLOW_ONCE, false, events::add);

        assertThatThrownBy(() -> agent.decide(WEB, sessionId, "call-1", ToolDecision.ALLOW_ONCE, false, events::add))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> agent.decide(WEB, sessionId, "call-1", ToolDecision.DENY_ONCE, false, events::add))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(tools.runs).hasValue(1);
        assertThat(model.prompts).hasSize(2);
    }

    @Test
    void aDecisionOnACallThatIsNotPendingHasNoEffect() {
        assertThatThrownBy(() -> agent.decide(WEB, sessionId, "call-1", ToolDecision.ALLOW_ONCE, false, events::add))
                .as("nothing parked yet").isInstanceOf(IllegalArgumentException.class);

        ask("Weather in Paris?");
        assertThatThrownBy(() -> agent.decide(WEB, sessionId, "call-9", ToolDecision.ALLOW_ONCE, false, events::add))
                .isInstanceOf(IllegalArgumentException.class);

        assertThat(tools.runs).hasValue(0);
        assertThat(turns.status(sessionId).isParked()).isTrue();
        assertThat(approvals.pending(sessionId)).extracting(PendingToolCall::key).containsExactly("call-1");
    }

    @Test
    void aDecisionForAnotherConversationsSessionHasNoEffect() {
        ask("Weather in Paris?");

        assertThatThrownBy(() -> agent.decide(ConversationKey.telegram(42, null), sessionId, "call-1", ToolDecision.ALLOW_ONCE, false, events::add))
                .isInstanceOf(IllegalArgumentException.class);

        assertThat(tools.runs).hasValue(0);
        assertThat(turns.status(sessionId).isParked()).isTrue();
    }

    @Test
    void aNewMessageInAParkedSessionDeniesThePendingCallFirst(CapturedOutput output) {
        ask("Weather in Paris?");
        events.clear();

        ask("Never mind, what about Rome?");

        assertThat(tools.runs).hasValue(0);
        assertThat(model.resultSeen("call-1")).isEqualTo(TurnStatusAdvisor.ABANDONED_DENY_MESSAGE);
        assertThat(events).first().isEqualTo(new AgentEvent.Decided("call-1", "weather", ToolApprovalOutcome.MOVED_ON, false));
        // The new message asks for the tool again, and that call waits
        assertThat(events).contains(new AgentEvent.AwaitingApproval(List.of(new PendingToolCall("call-2", "weather", ARGUMENTS, null)), false));
        assertThat(output).contains("toolCall=call-1 tool=weather outcome=moved_on");
    }

    @Test
    void aTurnLeftRunningByAnEarlierRunIsInterruptedAndTheNextMessageWorks() {
        turns.start(sessionId, "crashed-run");

        ask("Weather in Paris?");

        assertThat(events).last().isEqualTo(new AgentEvent.Done());
        assertThat(events).hasAtLeastOneElementOfType(AgentEvent.AwaitingApproval.class);
        assertThat(turns.status(sessionId).isParked()).isTrue();
    }

    @Test
    void aParkedTurnIsNotTakenForALeftOverOne() {
        ask("Weather in Paris?");

        store.sessionTurns.run(sessionId, () -> { });

        assertThat(turns.status(sessionId).isParked()).isTrue();
        agent.decide(WEB, sessionId, "call-1", ToolDecision.ALLOW_ONCE, false, events::add);
        assertThat(tools.runs).hasValue(1);
    }

    @Test
    void aChannelTurnThatParksIsDeniedRightAwayAndCompletes(CapturedOutput output) {
        ConversationKey telegram = ConversationKey.telegram(42, null);

        String reply = agent.respondTo(AgentRequest.chat(telegram, SessionChannel.TELEGRAM, "Weather in Paris?"));

        assertThat(reply).isEqualTo(ToolThenAnswerModel.answerFor(ToolApprovals.NO_ONE_TO_ASK_MESSAGE));
        assertThat(tools.runs).hasValue(0);
        String channelSession = store.chatSessions.active(telegram, SessionKind.CHAT, SessionChannel.TELEGRAM);
        assertThat(turns.status(channelSession).isParked()).isFalse();
        assertThat(turns.status(channelSession).isRunning()).isFalse();
        assertThat(output).contains("session=" + channelSession + " toolCall=call-1 tool=weather outcome=no_one_to_ask");
    }

    @Test
    void aTaskTurnThatParksIsDeniedRightAwayAndCompletes() {
        AgentRequest task = new AgentRequest(ConversationKey.task("task-1"), SessionKind.TASK, SessionChannel.INTERNAL, "Check the weather");

        Answer answer = agent.prompt(task, Answer.class);

        assertThat(answer.text()).isEqualTo("Tool said: " + ToolApprovals.NO_ONE_TO_ASK_MESSAGE);
        assertThat(tools.runs).hasValue(0);
    }

    @Test
    void aStreamedTurnWhoseCallerCannotAskIsDeniedRightAway() {
        agent.respondTo(AgentRequest.chat(WEB, sessionId, SessionChannel.WEB, "Weather in Paris?"), events::add);

        assertThat(events).doesNotHaveAnyElementsOfTypes(AgentEvent.AwaitingApproval.class);
        assertThat(events).contains(new AgentEvent.Token(ToolThenAnswerModel.answerFor(ToolApprovals.NO_ONE_TO_ASK_MESSAGE)));
        assertThat(events).last().isEqualTo(new AgentEvent.Done());
        assertThat(tools.runs).hasValue(0);
        assertThat(turns.status(sessionId).isParked()).isFalse();
    }

    record Answer(String text) {}

    private void ask(String message) {
        agent.respondTo(AgentRequest.chat(WEB, sessionId, SessionChannel.WEB, message).askingTheOwner(), events::add);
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
