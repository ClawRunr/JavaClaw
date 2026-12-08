package ai.javaclaw.channels;

import ai.javaclaw.ApprovingAgents;
import ai.javaclaw.agent.AgentRequest;
import ai.javaclaw.agent.ChatSessions;
import ai.javaclaw.agent.ConversationKey;
import ai.javaclaw.agent.DefaultAgent;
import ai.javaclaw.agent.PendingToolCall;
import ai.javaclaw.agent.SessionChannel;
import ai.javaclaw.agent.ToolApprovals;
import ai.javaclaw.agent.ToolGrants;
import ai.javaclaw.agent.ToolThenAnswerModel;
import ai.javaclaw.tools.ToolApprovalSettings;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springaicommunity.session.turn.TurnService;
import org.springframework.ai.session.DefaultSessionService;
import org.springframework.ai.session.InMemorySessionRepository;
import org.springframework.ai.session.SessionService;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tool approval in a messaging channel's private chat, on the main agent wired as the application
 * wires it ({@link ApprovingAgents}); only the model is faked: it calls the weather tool on new text
 * and then answers with what the tool said.
 */
@ExtendWith(OutputCaptureExtension.class)
class ChannelApprovalsTest {

    static final String ARGUMENTS = "{\"city\":\"Paris\"}";
    static final ConversationKey PRIVATE_CHAT = ConversationKey.telegram(42, null);
    static final ChannelApprovals.Format TELEGRAM = ChannelApprovals.Format.plain(4096);

    final InMemorySessionRepository repository = InMemorySessionRepository.builder().build();
    final SessionService sessions = DefaultSessionService.builder().sessionRepository(repository).build();
    final ChatSessions chatSessions = new ChatSessions(sessions, repository);
    final ToolGrants grants = ApprovingAgents.grants();
    final Tools tools = new Tools();
    ChannelApprovals approvals = channelApprovals();

    @Test
    void aPrivateChatParksAndGetsARequestThenApproveRunsTheCallAndTheAnswerComesBack(CapturedOutput output) {
        ChannelApprovals.Reply parked = askInThePrivateChat(PRIVATE_CHAT);

        String id = ChannelApprovals.shortId("call-1");
        assertThat(parked.answer()).isEmpty();
        assertThat(parked.requests()).containsExactly("""
                JavaClaw wants to run weather
                  city: Paris
                /approve_%s   /deny_%s""".formatted(id, id));
        assertThat(id).matches("[0-9a-f]{6}");
        assertThat(tools.runs).hasValue(0);

        ChannelApprovals.Reply answer = command(PRIVATE_CHAT, "/approve_" + id).orElseThrow();

        assertThat(tools.runs).hasValue(1);
        assertThat(answer.answer()).isEqualTo(ToolThenAnswerModel.answerFor("\"sunny\""));
        assertThat(answer.requests()).isEmpty();
        assertThat(output).contains("toolCall=call-1 tool=weather outcome=allowed channel=telegram");
    }

    @Test
    void denyDoesNotRunTheCall() {
        askInThePrivateChat(PRIVATE_CHAT);

        ChannelApprovals.Reply answer = command(PRIVATE_CHAT, "/deny_" + ChannelApprovals.shortId("call-1")).orElseThrow();

        assertThat(tools.runs).hasValue(0);
        assertThat(answer.answer()).isEqualTo(ToolThenAnswerModel.answerFor(ToolApprovals.DENY_MESSAGE));
    }

    @Test
    void theIdStillWorksAfterARestart() {
        askInThePrivateChat(PRIVATE_CHAT);

        // A new agent and new approvals on the same sessions: nothing of the first is kept
        approvals = channelApprovals();
        command(PRIVATE_CHAT, "/approve_" + ChannelApprovals.shortId("call-1")).orElseThrow();

        assertThat(tools.runs).hasValue(1);
    }

    @Test
    void aGroupChatIsDeniedRightAwayAndGetsNoRequest() {
        AgentRequest group = AgentRequest.chat(ConversationKey.telegram(-100, null), SessionChannel.TELEGRAM, "Weather?");

        ChannelApprovals.Reply reply = approvals.respond(group, TELEGRAM);

        assertThat(reply.requests()).isEmpty();
        assertThat(reply.answer()).isEqualTo(ToolThenAnswerModel.answerFor(ToolApprovals.NO_ONE_TO_ASK_MESSAGE));
        assertThat(tools.runs).hasValue(0);
    }

    @Test
    void anUnknownAStaleAndAnotherChatsIdRunNothing() {
        askInThePrivateChat(PRIVATE_CHAT);
        String id = ChannelApprovals.shortId("call-1");

        assertThat(command(PRIVATE_CHAT, "/approve_abcdef")).hasValue(ChannelApprovals.Reply.of(ChannelApprovals.NO_PENDING));
        assertThat(command(ConversationKey.telegram(43, null), "/approve_" + id))
                .as("another chat's id").hasValue(ChannelApprovals.Reply.of(ChannelApprovals.NO_PENDING));
        assertThat(tools.runs).hasValue(0);

        command(PRIVATE_CHAT, "/deny_" + id);
        assertThat(command(PRIVATE_CHAT, "/approve_" + id)).as("stale").hasValue(ChannelApprovals.Reply.of(ChannelApprovals.NO_PENDING));
        assertThat(tools.runs).hasValue(0);
    }

    @Test
    void aCommandMayNameThisBotButNotAnother() {
        askInThePrivateChat(PRIVATE_CHAT);
        String id = ChannelApprovals.shortId("call-1");

        assertThat(approvals.handleCommand(PRIVATE_CHAT, SessionChannel.TELEGRAM, "/approve_" + id + "@OtherBot",
                () -> "JavaClawBot", TELEGRAM)).isEmpty();
        assertThat(approvals.handleCommand(PRIVATE_CHAT, SessionChannel.TELEGRAM, "/approve_" + id + "@javaclawbot",
                () -> "JavaClawBot", TELEGRAM)).isPresent();
        assertThat(tools.runs).hasValue(1);
    }

    @Test
    void aLongValueIsCutAndTheRequestOffersOnlyDeny() {
        String request = ChannelApprovals.request(
                new PendingToolCall("call-9", "WebFetch", "{\"url\":\"https://example.com/" + "a".repeat(400) + "\"}", null), TELEGRAM);

        String id = ChannelApprovals.shortId("call-9");
        assertThat(request).contains("  url: https://example.com/" + "a".repeat(300 - "https://example.com/".length()) + "…\n")
                .contains(ChannelApprovals.NOT_IN_FULL)
                .endsWith("/deny_" + id)
                .doesNotContain("/approve_");
    }

    @Test
    void aRequestOverTheChannelsLimitIsCutToFitAfterEscaping() {
        StringBuilder arguments = new StringBuilder("{");
        for (int i = 0; i < 20; i++) {
            arguments.append(i == 0 ? "" : ",").append("\"field_").append(i).append("\":\"").append("x_".repeat(140)).append("\"");
        }
        ChannelApprovals.Format discord = ChannelApprovals.Format.markdown(2000);

        String request = ChannelApprovals.request(new PendingToolCall("call-7", "Write", arguments.append("}").toString(), null), discord);

        assertThat(request.length()).isLessThanOrEqualTo(2000);
        assertThat(request).startsWith("JavaClaw wants to run Write\n  field\\_0: x\\_x\\_")
                .contains(ChannelApprovals.NOT_IN_FULL)
                .endsWith("/deny\\_" + ChannelApprovals.shortId("call-7"))
                .doesNotContain("/approve");
    }

    @Test
    void controlAndBidiCharactersAreNotShown() {
        String request = ChannelApprovals.request(new PendingToolCall("call-3", "Rea\u202Ed",
                "{\"path\":\"safe\u202E\u2066txt.exe\\u0007\\n\\rnext\u200F\"}", null), TELEGRAM);

        assertThat(request).isEqualTo("""
                JavaClaw wants to run Read
                  path: safetxt.exenext
                /approve_%1$s   /deny_%1$s""".formatted(ChannelApprovals.shortId("call-3")));
    }

    private ChannelApprovals.Reply askInThePrivateChat(ConversationKey chat) {
        return approvals.respond(AgentRequest.chat(chat, SessionChannel.TELEGRAM, "Weather in Paris?").askingTheOwner(), TELEGRAM);
    }

    private Optional<ChannelApprovals.Reply> command(ConversationKey chat, String text) {
        return approvals.handleCommand(chat, SessionChannel.TELEGRAM, text, () -> "JavaClawBot", TELEGRAM);
    }

    /** The approvals over a new agent, as after a restart; the sessions and grants are kept. */
    private ChannelApprovals channelApprovals() {
        DefaultAgent agent = ApprovingAgents.agent(new ToolThenAnswerModel("weather", ARGUMENTS), sessions, chatSessions,
                ToolApprovalSettings.askForEveryTool(), grants, tools);
        return new ChannelApprovals(agent, chatSessions, new ToolApprovals(sessions, new TurnService(sessions), grants));
    }

    static class Tools {
        final AtomicInteger runs = new AtomicInteger();

        @Tool(description = "Current weather for a city")
        String weather(String city) {
            runs.incrementAndGet();
            return "sunny";
        }
    }
}
