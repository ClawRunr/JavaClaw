package ai.javaclaw.channels.telegram;

import static org.mockito.Mockito.doAnswer;
import java.util.function.Consumer;
import java.util.List;
import org.telegram.telegrambots.meta.api.objects.chat.Chat;
import ai.javaclaw.agent.ToolDecision;
import ai.javaclaw.agent.PendingToolCall;
import ai.javaclaw.agent.AgentEvent;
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
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.telegram.telegrambots.meta.api.methods.GetMe;
import org.telegram.telegrambots.meta.api.methods.ParseMode;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.objects.Update;
import org.telegram.telegrambots.meta.api.objects.User;
import org.telegram.telegrambots.meta.api.objects.message.Message;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;
import org.telegram.telegrambots.meta.generics.TelegramClient;

import java.util.List;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class TelegramChannelTest {

    @Mock
    private TelegramClient telegramClient;

    @Mock
    private Agent agent;

    @Mock
    private ChatSessions chatSessions;

    @Mock
    private ToolApprovals toolApprovals;

    // -----------------------------------------------------------------------
    // Ignored updates
    // -----------------------------------------------------------------------

    @Test
    void ignoresUpdatesWithoutMessage() {
        TelegramChannel channel = channel("allowed_user");
        Update update = mock(Update.class);
        when(update.hasMessage()).thenReturn(false);

        channel.consume(update);

        verifyNoInteractions(agent, telegramClient);
    }

    @Test
    void ignoresUpdatesWithoutText() {
        TelegramChannel channel = channel("allowed_user");
        Update update = mock(Update.class);
        Message message = mock(Message.class);
        when(update.hasMessage()).thenReturn(true);
        when(update.getMessage()).thenReturn(message);
        when(message.hasText()).thenReturn(false);

        channel.consume(update);

        verifyNoInteractions(agent, telegramClient);
    }

    @Test
    void ignoresMessagesFromNullUsername() {
        TelegramChannel channel = channel("allowed_user");
        Update update = mock(Update.class);
        Message message = mock(Message.class);
        when(update.hasMessage()).thenReturn(true);
        when(update.getMessage()).thenReturn(message);
        when(message.hasText()).thenReturn(true);
        when(message.getFrom()).thenReturn(null);

        channel.consume(update);

        verifyNoInteractions(agent, telegramClient);
    }

    @Test
    void ignoresMessagesFromUnauthorizedUser() {
        TelegramChannel channel = channel("allowed_user");

        channel.consume(updateFromUnknownUser("other_user"));

        verify(agent, never()).respondTo(any(AgentRequest.class));
        verifyNoInteractions(telegramClient);
    }

    // -----------------------------------------------------------------------
    // Username matching
    // -----------------------------------------------------------------------

    @Test
    void usernameMatchingIsCaseInsensitive() {
        TelegramChannel channel = channel("Allowed_User");
        when(agent.respondTo(any(AgentRequest.class))).thenReturn("hi");

        channel.consume(updateFrom("allowed_user", "hello", 42L, null));

        verify(agent).respondTo(any(AgentRequest.class));
    }

    @Test
    void stripsLeadingAtFromConfiguredUsername() {
        TelegramChannel channel = channel("@Allowed_User");
        when(agent.respondTo(any(AgentRequest.class))).thenReturn("hi");

        channel.consume(updateFrom("allowed_user", "hello", 42L, null));

        verify(agent).respondTo(any(AgentRequest.class));
    }

    @Test
    void stripsLeadingAtFromIncomingUsername() {
        TelegramChannel channel = channel("allowed_user");
        when(agent.respondTo(any(AgentRequest.class))).thenReturn("hi");

        channel.consume(updateFrom("@allowed_user", "hello", 42L, null));

        verify(agent).respondTo(any(AgentRequest.class));
    }

    // -----------------------------------------------------------------------
    // Conversation ID and SendMessage
    // -----------------------------------------------------------------------

    @Test
    void usesChannelChatIdAsConversationId() {
        TelegramChannel channel = channel("allowed_user");
        when(agent.respondTo(any(AgentRequest.class))).thenReturn("hi");

        channel.consume(updateFrom("allowed_user", "hello", 42L, null));

        verify(agent).respondTo(AgentRequest.chat(ConversationKey.telegram(42, null), SessionChannel.TELEGRAM, "hello"));
    }

    @Test
    void includesMessageThreadIdInConversationId() {
        TelegramChannel channel = channel("allowed_user");
        when(agent.respondTo(any(AgentRequest.class))).thenReturn("hi");

        channel.consume(updateFrom("allowed_user", "hello", 42L, 567));

        verify(agent).respondTo(AgentRequest.chat(ConversationKey.telegram(42, 567), SessionChannel.TELEGRAM, "hello"));
    }

    @Test
    void sendsAgentResponseToCorrectChatId() throws TelegramApiException {
        TelegramChannel channel = channel("allowed_user");
        when(agent.respondTo(any(AgentRequest.class))).thenReturn("hi");

        channel.consume(updateFrom("allowed_user", "hello", 42L, null));

        verify(telegramClient).execute(argThat((SendMessage msg) ->
                "42".equals(msg.getChatId()) && "hi".equals(msg.getText())));
    }

    @Test
    void passesMessageThreadIdToSendMessage() throws TelegramApiException {
        TelegramChannel channel = channel("allowed_user");
        when(agent.respondTo(any(AgentRequest.class))).thenReturn("hi");

        channel.consume(updateFrom("allowed_user", "hello", 42L, 567));

        verify(telegramClient).execute(argThat((SendMessage msg) ->
                Integer.valueOf(567).equals(msg.getMessageThreadId())));
    }

    @Test
    void doesNotSetMessageThreadIdWhenAbsent() throws TelegramApiException {
        TelegramChannel channel = channel("allowed_user");
        when(agent.respondTo(any(AgentRequest.class))).thenReturn("hi");

        channel.consume(updateFrom("allowed_user", "hello", 42L, null));

        verify(telegramClient).execute(argThat((SendMessage msg) ->
                msg.getMessageThreadId() == null));
    }

    // -----------------------------------------------------------------------
    // sendMessage fallback
    // -----------------------------------------------------------------------

    @Test
    void sendMessageDoesNothingWhenNoChatIdKnown() {
        TelegramChannel channel = channel("allowed_user");

        // No message has been consumed yet, so chatId is unknown
        channel.sendMessage("hello");

        verifyNoInteractions(telegramClient);
    }

    // -----------------------------------------------------------------------
    // Message formatting (Markdown → HTML)
    // -----------------------------------------------------------------------

    @Test
    void sendMessageConvertsMarkdownToTelegramHtml() throws TelegramApiException {
        TelegramChannel channel = channel("allowed_user");
        when(agent.respondTo(any(AgentRequest.class)))
                .thenReturn("Here is **bold** text and a [link](https://example.com)");

        channel.consume(updateFrom("allowed_user", "hello", 42L, 567));

        verify(telegramClient).execute(argThat((SendMessage msg) ->
                ParseMode.HTML.equals(msg.getParseMode()) &&
                        "Here is <strong>bold</strong> text and a <a href=\"https://example.com\">link</a>"
                                .equals(msg.getText())
        ));
    }


    @Test
    void sendMessageFallbacksToSendingRawTextWhenFailingToSendHtml() throws TelegramApiException {
        TelegramChannel channel = channel("allowed_user");
        when(agent.respondTo(any(AgentRequest.class)))
                .thenReturn("Here is **bold** text and an image: ![An example image](/assets/images/clawrunr.png)");

        when(telegramClient.execute(argThat((SendMessage msg) ->
                ParseMode.HTML.equals(msg.getParseMode())
        ))).thenThrow(new TelegramApiException("Invalid HTML"));

        channel.consume(updateFrom("allowed_user", "hello", 42L, 567));

        verify(telegramClient).execute(argThat((SendMessage msg) ->
                msg.getParseMode() == null &&
                        msg.getText().equals("Here is **bold** text and an image: ![An example image](/assets/images/clawrunr.png)")
        ));
    }

    // -----------------------------------------------------------------------
    // Long message splitting
    // -----------------------------------------------------------------------

    @Test
    void splitsResponsesLongerThanTelegramLimitIntoMultipleMessages() throws TelegramApiException {
        TelegramChannel channel = channel("allowed_user");
        String line = "word ".repeat(20);
        String paragraph = (line + "\n").repeat(45); // ~4500 chars, exceeds the 4096-char Telegram limit
        String longResponse = paragraph + "\n" + paragraph;
        when(agent.respondTo(anyString(), anyString())).thenReturn(longResponse);

        channel.consume(updateFrom("allowed_user", "hello", 42L, null));

        ArgumentCaptor<SendMessage> captor = ArgumentCaptor.forClass(SendMessage.class);
        verify(telegramClient, atLeastOnce()).execute(captor.capture());

        List<SendMessage> sentMessages = captor.getAllValues();
        assertTrue(sentMessages.size() > 1, "expected the response to be split into multiple messages");
        for (SendMessage msg : sentMessages) {
            assertEquals("42", msg.getChatId());
            assertTrue(msg.getText().length() <= 4096, "chunk exceeds Telegram's message size limit");
        }

        String reconstructed = sentMessages.stream()
                .map(SendMessage::getText)
                .collect(Collectors.joining(" "))
                .replaceAll("\\s+", " ")
                .trim();
        String normalizedOriginal = longResponse.replaceAll("\\s+", " ").trim();
        assertEquals(normalizedOriginal, reconstructed);
    }

    @Test
    void doesNotSplitResponsesWithinTelegramLimit() throws TelegramApiException {
        TelegramChannel channel = channel("allowed_user");
        when(agent.respondTo(anyString(), anyString())).thenReturn("a short response");

        channel.consume(updateFrom("allowed_user", "hello", 42L, null));

        verify(telegramClient, times(1)).execute(argThat((SendMessage msg) ->
                "42".equals(msg.getChatId())));
    }

    @Test
    void doesNotSplitEmojiSurrogatePairAcrossChunks() throws TelegramApiException {
        TelegramChannel channel = channel("allowed_user");
        String longResponse = "a".repeat(4095) + "😀" + "a".repeat(500);
        when(agent.respondTo(anyString(), anyString())).thenReturn(longResponse);

        channel.consume(updateFrom("allowed_user", "hello", 42L, null));

        ArgumentCaptor<SendMessage> captor = ArgumentCaptor.forClass(SendMessage.class);
        verify(telegramClient, atLeastOnce()).execute(captor.capture());

        List<SendMessage> sentMessages = captor.getAllValues();
        assertTrue(sentMessages.size() > 1, "expected the response to be split into multiple messages");
        for (SendMessage msg : sentMessages) {
            assertNoBrokenSurrogates(msg.getText());
        }

        String reconstructed = sentMessages.stream().map(SendMessage::getText).collect(Collectors.joining());
        assertEquals(longResponse, reconstructed);
    }

    @Test
    void splitChunksRespectRenderedHtmlLengthNotRawMarkdownLength() throws TelegramApiException {
        TelegramChannel channel = channel("allowed_user");
        String longResponse = "**bold** ".repeat(600);
        when(agent.respondTo(anyString(), anyString())).thenReturn(longResponse);

        channel.consume(updateFrom("allowed_user", "hello", 42L, null));

        ArgumentCaptor<SendMessage> captor = ArgumentCaptor.forClass(SendMessage.class);
        verify(telegramClient, atLeastOnce()).execute(captor.capture());

        List<SendMessage> sentMessages = captor.getAllValues();
        assertTrue(sentMessages.size() > 1, "expected the response to be split into multiple messages");
        for (SendMessage msg : sentMessages) {
            assertTrue(msg.getText().length() <= 4096, "rendered chunk exceeds Telegram's message size limit");
        }
    }

    private void assertNoBrokenSurrogates(String text) {
        if (text.isEmpty()) return;
        assertTrue(!Character.isHighSurrogate(text.charAt(text.length() - 1)),
                "chunk ends with an unpaired high surrogate: " + text);
        assertTrue(!Character.isLowSurrogate(text.charAt(0)),
                "chunk starts with an unpaired low surrogate: " + text);
    }

    // -----------------------------------------------------------------------
    // helpers
    // -----------------------------------------------------------------------

    private TelegramChannel channel(String allowedUsername) {
        return new TelegramChannel("token", allowedUsername, telegramClient, agent, new ChatCommands(chatSessions),
                new ChannelApprovals(agent, chatSessions, toolApprovals), new ChannelRegistry());
    }

    private Update updateFromUnknownUser(String username) {
        Update update = mock(Update.class);
        Message message = mock(Message.class);
        User user = mock(User.class);
        when(update.hasMessage()).thenReturn(true);
        when(update.getMessage()).thenReturn(message);
        when(message.hasText()).thenReturn(true);
        when(message.getFrom()).thenReturn(user);
        when(user.getUserName()).thenReturn(username);
        return update;
    }

    private Update updateFrom(String username, String text, long chatId, Integer messageThreadId) {
        Update update = mock(Update.class);
        Message message = mock(Message.class);
        User user = mock(User.class);

        when(update.hasMessage()).thenReturn(true);
        when(update.getMessage()).thenReturn(message);
        when(message.hasText()).thenReturn(true);
        when(message.getText()).thenReturn(text);
        when(message.getChatId()).thenReturn(chatId);
        when(message.getMessageThreadId()).thenReturn(messageThreadId);
        when(message.getFrom()).thenReturn(user);
        when(user.getUserName()).thenReturn(username);

        return update;
    }

    // -----------------------------------------------------------------------
    // /new
    // -----------------------------------------------------------------------

    @Test
    void newStartsANewSessionInsteadOfAskingTheAgent() throws TelegramApiException {
        TelegramChannel channel = channel("allowed_user");

        channel.consume(updateFrom("allowed_user", "/new Groceries", 42L, 567));

        verify(chatSessions).create(ConversationKey.telegram(42, 567), SessionKind.CHAT, SessionChannel.TELEGRAM, "Groceries");
        verify(agent, never()).respondTo(any(AgentRequest.class));
        verify(telegramClient).execute(argThat((SendMessage msg) -> msg.getText().equals("Started a new conversation.")));
    }

    @Test
    void newAddressedToThisBotStartsANewSession() throws TelegramApiException {
        TelegramChannel channel = channel("allowed_user");
        User bot = mock(User.class);
        when(bot.getUserName()).thenReturn("JavaClawBot");
        when(telegramClient.execute(any(GetMe.class))).thenReturn(bot);

        channel.consume(updateFrom("allowed_user", "/new@javaclawbot", 42L, null));

        verify(chatSessions).create(eq(ConversationKey.telegram(42, null)), eq(SessionKind.CHAT), eq(SessionChannel.TELEGRAM), isNull());
        verify(agent, never()).respondTo(any(AgentRequest.class));
    }

    @Test
    void newAddressedToAnotherBotGoesToTheAgent() throws TelegramApiException {
        TelegramChannel channel = channel("allowed_user");
        User bot = mock(User.class);
        when(bot.getUserName()).thenReturn("JavaClawBot");
        when(telegramClient.execute(any(GetMe.class))).thenReturn(bot);
        when(agent.respondTo(any(AgentRequest.class))).thenReturn("hi");

        channel.consume(updateFrom("allowed_user", "/new@OtherBot", 42L, null));

        verify(agent).respondTo(AgentRequest.chat(ConversationKey.telegram(42, null), SessionChannel.TELEGRAM, "/new@OtherBot"));
        verifyNoInteractions(chatSessions);
    }

    // -----------------------------------------------------------------------
    // Tool approval
    // -----------------------------------------------------------------------

    @Test
    void aPrivateChatSendsTheRequestForAWaitingCallAsPlainText() throws TelegramApiException {
        TelegramChannel channel = channel("allowed_user");
        PendingToolCall call = new PendingToolCall("call-1", "WebFetch", "{\"url\":\"https://example.com/page\"}", null);
        doAnswer(invocation -> {
            Consumer<AgentEvent> events = invocation.getArgument(1);
            events.accept(new AgentEvent.AwaitingApproval(List.of(call), false));
            events.accept(new AgentEvent.Done());
            return null;
        }).when(agent).respondTo(eq(AgentRequest.chat(ConversationKey.telegram(42, null), SessionChannel.TELEGRAM, "fetch it")
                .askingTheOwner()), any());

        channel.consume(updateFrom("allowed_user", "fetch it", 42L, null, chat(true)));

        String id = ChannelApprovals.shortId("call-1");
        verify(telegramClient).execute(argThat((SendMessage msg) -> msg.getParseMode() == null && msg.getText().equals("""
                JavaClaw wants to run WebFetch
                  url: https://example.com/page
                /approve_%s   /deny_%s""".formatted(id, id))));
        verify(agent, never()).respondTo(any(AgentRequest.class));
    }

    @Test
    void approveIsHandledBeforeTheModelAndResumesTheTurnInThisChat() throws TelegramApiException {
        TelegramChannel channel = channel("allowed_user");
        ConversationKey chat = ConversationKey.telegram(42, null);
        when(chatSessions.active(chat, SessionKind.CHAT, SessionChannel.TELEGRAM)).thenReturn("session-1");
        when(toolApprovals.pending("session-1")).thenReturn(List.of(new PendingToolCall("call-1", "WebFetch", "{}", null)));
        doAnswer(invocation -> {
            Consumer<AgentEvent> events = invocation.getArgument(5);
            events.accept(new AgentEvent.Token("The page says hello."));
            events.accept(new AgentEvent.Done());
            return null;
        }).when(agent).decide(eq(chat), eq("session-1"), eq("call-1"), eq(ToolDecision.ALLOW), eq(false), any());

        channel.consume(updateFrom("allowed_user", "/approve_" + ChannelApprovals.shortId("call-1"), 42L, null, chat(true)));

        verify(telegramClient).execute(argThat((SendMessage msg) -> msg.getText().equals("The page says hello.")));
        verify(agent, never()).respondTo(any(AgentRequest.class), any());
    }

    @Test
    void aGroupChatIsNotAskedAndItsCallsAreDeniedRightAway() throws TelegramApiException {
        TelegramChannel channel = channel("allowed_user");
        when(agent.respondTo(any(AgentRequest.class))).thenReturn("I could not run that here.");

        channel.consume(updateFrom("allowed_user", "fetch it", -100L, null, chat(false)));

        verify(agent).respondTo(AgentRequest.chat(ConversationKey.telegram(-100, null), SessionChannel.TELEGRAM, "fetch it"));
        verify(agent, never()).respondTo(any(AgentRequest.class), any());
    }

    private static Chat chat(boolean privateChat) {
        Chat chat = mock(Chat.class);
        when(chat.isUserChat()).thenReturn(privateChat);
        return chat;
    }

    private Update updateFrom(String username, String text, long chatId, Integer messageThreadId, Chat chat) {
        Update update = updateFrom(username, text, chatId, messageThreadId);
        when(update.getMessage().getChat()).thenReturn(chat);
        return update;
    }
}
