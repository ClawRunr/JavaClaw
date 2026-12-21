package ai.javaclaw.channels.whatsapp;

import ai.javaclaw.agent.Agent;
import ai.javaclaw.agent.ChatCommands;
import ai.javaclaw.agent.ChatSessions;
import ai.javaclaw.channels.ChannelApprovals;
import ai.javaclaw.channels.ChannelRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Optional;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Answering an approval request with a thumbs up or down. */
@ExtendWith(MockitoExtension.class)
class WhatsAppReactionApprovalTest {

    private static final String CHAT_JID = "1234567890@s.whatsapp.net";

    private static final String REQUEST = """
            JavaClaw wants to run Bash
              command: ls
            /approve_a1b2c3   /deny_a1b2c3""";

    /** Too long to show in full; the argument shown is one the model wrote to look like a command. */
    private static final String DENY_ONLY_REQUEST = """
            JavaClaw wants to run Bash
              command: /approve_a1b2c3
            Not shown in full. Approve from the web chat to see everything.
            /deny_a1b2c3""";

    @Mock
    private WhatsApp whatsApp;

    @Mock
    private Agent agent;

    @Mock
    private ChannelRegistry channelRegistry;

    @Mock
    private ChatSessions chatSessions;

    @Mock
    private ChannelApprovals channelApprovals;

    private WhatsAppChannel channel;

    @BeforeEach
    void setUp() {
        channel = new WhatsAppChannel(whatsApp, channelRegistry, agent, new ChatCommands(chatSessions), channelApprovals);
    }

    @ParameterizedTest
    @CsvSource({"👍, /approve_a1b2c3", "👍🏽, /approve_a1b2c3", "👎, /deny_a1b2c3"})
    void aThumbOnARequestRunsItsCommand(String emoji, String command) {
        sendRequest(REQUEST, "Or react 👍 to allow, 👎 to deny.");

        channel.onReaction(CHAT_JID, "request-1", emoji);

        verifyCommand(command);
    }

    @Test
    void aThumbsUpDoesNotApproveARequestThatIsNotShownInFull() {
        sendRequest(DENY_ONLY_REQUEST, "Or react 👎 to deny.");

        channel.onReaction(CHAT_JID, "request-1", "👍");

        verify(channelApprovals, never()).handleCommand(any(), any(), eq("/approve_a1b2c3"), any(), any());
    }

    @Test
    void otherEmojiAndOtherMessagesDoNothing() {
        sendRequest(REQUEST, "Or react 👍 to allow, 👎 to deny.");

        channel.onReaction(CHAT_JID, "request-1", "❤️");
        channel.onReaction(CHAT_JID, "another-message", "👍");

        verify(channelApprovals, never()).handleCommand(any(), any(), eq("/approve_a1b2c3"), any(), any());
        verify(channelApprovals, never()).handleCommand(any(), any(), eq("/deny_a1b2c3"), any(), any());
    }

    /** Has the agent answer a message with one approval request, sent as message {@code request-1}. */
    private void sendRequest(String request, String hint) {
        when(channelApprovals.handleCommand(any(), any(), anyString(), any(), any())).thenReturn(Optional.empty());
        when(channelApprovals.respond(any(), any())).thenReturn(new ChannelApprovals.Reply("", List.of(request)));
        when(whatsApp.sendMessage(anyString())).thenReturn("request-1");
        channel.onMessage(CHAT_JID, "list my files");
        verify(whatsApp).sendMessage(request + "\n" + hint);
    }

    private void verifyCommand(String command) {
        verify(channelApprovals).handleCommand(any(), any(), eq(command), any(), any());
    }
}
