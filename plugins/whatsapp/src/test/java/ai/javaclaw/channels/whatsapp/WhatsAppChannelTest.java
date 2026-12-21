package ai.javaclaw.channels.whatsapp;

import ai.javaclaw.agent.ToolApprovals;
import ai.javaclaw.channels.ChannelApprovals;
import ai.javaclaw.agent.Agent;
import ai.javaclaw.agent.AgentRequest;
import ai.javaclaw.agent.ChatCommands;
import ai.javaclaw.agent.ChatSessions;
import ai.javaclaw.agent.ConversationKey;
import ai.javaclaw.agent.SessionKind;
import ai.javaclaw.agent.SessionChannel;
import ai.javaclaw.channels.ChannelRegistry;
import ai.javaclaw.channels.whatsapp.WhatsAppChannel.WhatsAppChannelMessageReceivedEvent;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.mockito.ArgumentMatchers.eq;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class WhatsAppChannelTest {

    private static final String ALLOWED_JID = "1234567890@s.whatsapp.net";

    @Mock
    private WhatsApp whatsApp;

    @Mock
    private Agent agent;

    @Mock
    private ChannelRegistry channelRegistry;

    @Mock
    private ChatSessions chatSessions;

    private WhatsAppChannel channel;

    @BeforeEach
    void setUp() {
        channel = new WhatsAppChannel(true, whatsApp, channelRegistry, agent, new ChatCommands(chatSessions),
                new ChannelApprovals(agent, chatSessions, org.mockito.Mockito.mock(ToolApprovals.class)));
    }

    @Test
    void anIdleChannelNeitherStartsWacliNorRegisters() {
        WhatsAppChannel idle = new WhatsAppChannel(false, whatsApp, channelRegistry, agent, new ChatCommands(chatSessions),
                new ChannelApprovals(agent, chatSessions, org.mockito.Mockito.mock(ToolApprovals.class)));

        idle.start();
        idle.stop();

        assertThat(idle.isConfigured()).isFalse();
        verifyNoInteractions(whatsApp, channelRegistry);
    }

    @Test
    void startRegistersItselfAsReceiverAndChannel() {
        when(whatsApp.start()).thenReturn(true);

        channel.start();

        verify(whatsApp).registerMessageReceiver(any());
        verify(channelRegistry).registerChannel(channel);
    }

    @Test
    void doesNotRegisterWhenWhatsAppCannotStart() {
        when(whatsApp.start()).thenReturn(false);

        channel.start();

        verify(whatsApp, never()).registerMessageReceiver(any());
        verifyNoInteractions(channelRegistry);
    }

    @Test
    void stopUnregistersChannelFromRegistry() {
        channel.stop();

        verify(whatsApp).stop();
        verify(channelRegistry).unregisterChannel(channel);
    }

    @Test
    void sendMessageGoesToWhatsApp() {
        channel.sendMessage("hi there");

        verify(whatsApp).sendMessage("hi there");
    }

    @Test
    void answersWhatTheAgentReplies() {
        agentAnswers(AgentRequest.chat(ConversationKey.whatsApp(ALLOWED_JID), SessionChannel.WHATSAPP, "hello"), _ -> "hi there");

        channel.onMessage(ALLOWED_JID, "hello");

        verify(whatsApp).sendMessage("hi there");
    }

    @Test
    void publishesAnEventNamingTheChatAsTheConversation() {
        agentAnswers(AgentRequest.chat(ConversationKey.whatsApp(ALLOWED_JID), SessionChannel.WHATSAPP, "hello"), _ -> "hi there");

        channel.onMessage(ALLOWED_JID, "hello");

        ArgumentCaptor<WhatsAppChannelMessageReceivedEvent> published =
                ArgumentCaptor.forClass(WhatsAppChannelMessageReceivedEvent.class);
        verify(channelRegistry).publishMessageReceivedEvent(published.capture());
        assertThat(published.getValue().getChannel()).isEqualTo(WhatsAppChannel.CHANNEL_ID);
        assertThat(published.getValue().getMessage()).isEqualTo("hello");
        assertThat(published.getValue().getConversationId()).isEqualTo(ALLOWED_JID);
    }

    @Test
    void publishesTheEventBeforeAskingTheAgent() {
        // The agent turn takes seconds; the registry has to know which channel is live before then,
        // or a task finishing mid-turn would have its reply routed somewhere else.
        agentAnswers(AgentRequest.chat(ConversationKey.whatsApp(ALLOWED_JID), SessionChannel.WHATSAPP, "hello"), invocation -> {
            verify(channelRegistry).publishMessageReceivedEvent(any());
            return "hi there";
        });

        channel.onMessage(ALLOWED_JID, "hello");

        verify(whatsApp).sendMessage("hi there");
    }

    @Test
    void swallowsAgentFailures() {
        agentAnswers(AgentRequest.chat(ConversationKey.whatsApp(ALLOWED_JID), SessionChannel.WHATSAPP, "hello"), _ -> { throw new RuntimeException("boom"); });

        channel.onMessage(ALLOWED_JID, "hello");

        verify(whatsApp, never()).sendMessage(anyString());
    }

    @Test
    void newStartsANewSessionInsteadOfAskingTheAgent() {
        channel.onMessage(ALLOWED_JID, "/NEW");

        verify(chatSessions).create(ConversationKey.whatsApp(ALLOWED_JID), SessionKind.CHAT, SessionChannel.WHATSAPP, null);
        verify(agent, never()).respondTo(any(AgentRequest.class));
        verify(whatsApp).sendMessage("Started a new conversation.");
    }

    /**
     * The agent answers a message in a private chat. There it may ask the owner to approve a tool
     * call, so the channel takes the streaming call, which reports the answer as events.
     */
    private void agentAnswers(AgentRequest request, org.mockito.stubbing.Answer<String> answer) {
        org.mockito.Mockito.doAnswer(invocation -> {
            java.util.function.Consumer<ai.javaclaw.agent.AgentEvent> events = invocation.getArgument(1);
            events.accept(new ai.javaclaw.agent.AgentEvent.Token(answer.answer(invocation)));
            events.accept(new ai.javaclaw.agent.AgentEvent.Done());
            return null;
        }).when(agent).respondTo(org.mockito.ArgumentMatchers.eq(request.askingTheOwner()), org.mockito.ArgumentMatchers.any());
    }
}
