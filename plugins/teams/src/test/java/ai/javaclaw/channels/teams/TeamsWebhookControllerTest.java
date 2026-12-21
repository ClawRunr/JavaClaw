package ai.javaclaw.channels.teams;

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
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.ignoreStubs;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class TeamsWebhookControllerTest {

    private static final long WAIT_FOR_BACKGROUND_WORK_MILLIS = 1_000;
    private static final String SERVICE_URL = "https://smba.example/";
    private static final String ALLOWED_USER = "29:allowed-user";

    @Mock
    private ChannelRegistry channelRegistry;

    @Mock
    private Agent agent;

    @Mock
    private TeamsChannel channel;

    @Mock
    private ChatSessions chatSessions;

    @Mock
    private BotFrameworkJwtValidator jwtValidator;

    private TeamsWebhookController controller(String allowedUserId) {
        TeamsProperties properties = new TeamsProperties();
        properties.setAllowedUserId(allowedUserId);
        // Most tests send "Bearer t"; lenient, because tests without a Bearer header never reach the validator
        lenient().when(jwtValidator.isValid("t", SERVICE_URL)).thenReturn(true);
        lenient().when(channel.isConfigured()).thenReturn(true);
        return new TeamsWebhookController(properties, channelRegistry, agent, new ChatCommands(chatSessions),
                new ChannelApprovals(agent, chatSessions, org.mockito.Mockito.mock(ToolApprovals.class)), channel, jwtValidator);
    }

    // -----------------------------------------------------------------------
    // Authorization
    // -----------------------------------------------------------------------

    @Test
    void isNotFoundWhileTheChannelIsIdle() {
        TeamsWebhookController controller = controller(ALLOWED_USER);
        when(channel.isConfigured()).thenReturn(false);

        ResponseEntity<Void> response = controller.webhook("Bearer t", activity("message", ALLOWED_USER, "hello", "conv-1"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        verifyNoInteractions(agent, channelRegistry, jwtValidator);
        verifyNoMoreInteractions(ignoreStubs(channel));
    }

    @Test
    void rejectsRequestsWithoutBearerToken() {
        ResponseEntity<Void> response =
                controller(ALLOWED_USER).webhook(null, activity("message", ALLOWED_USER, "hello", "conv-1"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        verifyNoInteractions(agent, channelRegistry, jwtValidator);
        verifyNoMoreInteractions(ignoreStubs(channel));
    }

    @Test
    void rejectsRequestWithInvalidJwt() {
        when(jwtValidator.isValid("bad-token", SERVICE_URL)).thenReturn(false);

        ResponseEntity<Void> response =
                controller(ALLOWED_USER).webhook("Bearer bad-token", activity("message", ALLOWED_USER, "hello", "conv-1"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        verifyNoInteractions(agent, channelRegistry);
        verifyNoMoreInteractions(ignoreStubs(channel));
    }

    @Test
    void passesTheActivityServiceUrlToTheValidator() {
        controller(ALLOWED_USER).webhook("Bearer t", activity("message", ALLOWED_USER, "hello", "conv-1"));

        verify(jwtValidator).isValid("t", SERVICE_URL);
    }

    @Test
    void rejectsAnEmptyBodyBecauseThereIsNoServiceUrlToCheckTheTokenAgainst() {
        ResponseEntity<Void> response = controller(ALLOWED_USER).webhook("Bearer t", null);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        verifyNoInteractions(agent, channelRegistry);
        verifyNoMoreInteractions(ignoreStubs(channel));
    }

    // -----------------------------------------------------------------------
    // Ignored activities
    // -----------------------------------------------------------------------

    @Test
    void ignoresNonMessageActivities() {
        controller(ALLOWED_USER).webhook("Bearer t", activity("conversationUpdate", ALLOWED_USER, null, "conv-1"));

        verifyNoInteractions(agent, channelRegistry);
        verifyNoMoreInteractions(ignoreStubs(channel));
    }

    @Test
    void ignoresActivitiesWithoutText() {
        controller(ALLOWED_USER).webhook("Bearer t", activity("message", ALLOWED_USER, null, "conv-1"));

        verifyNoInteractions(agent, channelRegistry);
        verifyNoMoreInteractions(ignoreStubs(channel));
    }

    @Test
    void ignoresActivitiesWithoutConversationId() {
        ResponseEntity<Void> response =
                controller(ALLOWED_USER).webhook("Bearer t", activity("message", ALLOWED_USER, "hello", null));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        verifyNoInteractions(agent, channelRegistry);
        verifyNoMoreInteractions(ignoreStubs(channel));
    }

    // -----------------------------------------------------------------------
    // User matching
    // -----------------------------------------------------------------------

    @Test
    void ignoresMessagesFromUnauthorizedUser() {
        controller(ALLOWED_USER).webhook("Bearer t", activity("message", "29:other-user", "hello", "conv-1"));

        verify(agent, never()).respondTo(any(AgentRequest.class));
        verifyNoMoreInteractions(ignoreStubs(channel));
    }

    @Test
    void rejectsEveryoneWhenNoAllowedUserIsConfigured() {
        controller(null).webhook("Bearer t", activity("message", ALLOWED_USER, "hello", "conv-1"));
        controller("  ").webhook("Bearer t", activity("message", ALLOWED_USER, "hello", "conv-1"));

        verifyNoInteractions(agent, channelRegistry);
        verifyNoMoreInteractions(ignoreStubs(channel));
    }

    @Test
    void acceptsMessagesFromTheConfiguredTeamsUserId() {
        agentAnswers(AgentRequest.chat(ConversationKey.teams("conv-1"), SessionChannel.TEAMS, "hello"), _ -> "hi!");

        controller(ALLOWED_USER).webhook("Bearer t", activity("message", ALLOWED_USER, "hello", "conv-1"));

        verify(agent, timeout(WAIT_FOR_BACKGROUND_WORK_MILLIS)).respondTo(eq(AgentRequest.chat(ConversationKey.teams("conv-1"), SessionChannel.TEAMS, "hello").askingTheOwner()), any());
    }

    @Test
    void acceptsMessagesFromTheConfiguredEntraObjectId() {
        agentAnswers(AgentRequest.chat(ConversationKey.teams("conv-1"), SessionChannel.TEAMS, "hello"), _ -> "hi!");
        TeamsActivityPayload activity = new TeamsActivityPayload("message", "activity-1", SERVICE_URL, "msteams", "hello",
                new TeamsActivityPayload.From("29:some-teams-id", "Some User", "AAD-OBJECT-ID"),
                new TeamsActivityPayload.Conversation("conv-1", "personal"));

        controller("aad-object-id").webhook("Bearer t", activity);

        verify(agent, timeout(WAIT_FOR_BACKGROUND_WORK_MILLIS)).respondTo(eq(AgentRequest.chat(ConversationKey.teams("conv-1"), SessionChannel.TEAMS, "hello").askingTheOwner()), any());
    }

    // -----------------------------------------------------------------------
    // Conversation type
    // -----------------------------------------------------------------------

    @Test
    void ignoresMessagesFromTheAllowedUserInAChannel() {
        ResponseEntity<Void> response = controller(ALLOWED_USER)
                .webhook("Bearer t", activity("message", ALLOWED_USER, "hello", "conv-1", "channel"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        verifyNoInteractions(agent, channelRegistry);
        verifyNoMoreInteractions(ignoreStubs(channel));
    }

    @Test
    void ignoresMessagesFromTheAllowedUserInAGroupChat() {
        ResponseEntity<Void> response = controller(ALLOWED_USER)
                .webhook("Bearer t", activity("message", ALLOWED_USER, "hello", "conv-1", "groupChat"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        verifyNoInteractions(agent, channelRegistry);
        verifyNoMoreInteractions(ignoreStubs(channel));
    }

    // -----------------------------------------------------------------------
    // Conversation ID and replies
    // -----------------------------------------------------------------------

    @Test
    void handsTheMessageToTheAgentAndRepliesThroughTheChannel() {
        agentAnswers(AgentRequest.chat(ConversationKey.teams("conv-1"), SessionChannel.TEAMS, "hello"), _ -> "hi!");
        TeamsConversationReference reference = new TeamsConversationReference(SERVICE_URL, "conv-1");

        ResponseEntity<Void> response = controller(ALLOWED_USER)
                .webhook("Bearer t", activity("message", ALLOWED_USER, "hello", "conv-1", "personal"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        verify(channel).updateConversationReference(reference);
        verify(channelRegistry).publishMessageReceivedEvent(any(TeamsChannelMessageReceivedEvent.class));
        verify(agent, timeout(WAIT_FOR_BACKGROUND_WORK_MILLIS)).respondTo(eq(AgentRequest.chat(ConversationKey.teams("conv-1"), SessionChannel.TEAMS, "hello").askingTheOwner()), any());
        verify(channel, timeout(WAIT_FOR_BACKGROUND_WORK_MILLIS)).sendMessage(reference, "hi!");
    }

    @Test
    void repliesToTheConversationTheMessageCameFromEvenWhenAnotherMessageArrivesMeanwhile() throws Exception {
        CountDownLatch secondMessageReceived = new CountDownLatch(1);
        agentAnswers(AgentRequest.chat(ConversationKey.teams("conv-1"), SessionChannel.TEAMS, "first"), invocation -> {
            // Still busy with the first message while the second one comes in
            secondMessageReceived.await(WAIT_FOR_BACKGROUND_WORK_MILLIS, TimeUnit.MILLISECONDS);
            return "answer-1";
        });
        agentAnswers(AgentRequest.chat(ConversationKey.teams("conv-2"), SessionChannel.TEAMS, "second"), _ -> "answer-2");
        TeamsWebhookController controller = controller(ALLOWED_USER);

        controller.webhook("Bearer t", activity("message", ALLOWED_USER, "first", "conv-1"));
        controller.webhook("Bearer t", activity("message", ALLOWED_USER, "second", "conv-2"));
        secondMessageReceived.countDown();

        verify(channel, timeout(WAIT_FOR_BACKGROUND_WORK_MILLIS))
                .sendMessage(new TeamsConversationReference(SERVICE_URL, "conv-1"), "answer-1");
        verify(channel, timeout(WAIT_FOR_BACKGROUND_WORK_MILLIS))
                .sendMessage(new TeamsConversationReference(SERVICE_URL, "conv-2"), "answer-2");
    }

    // -----------------------------------------------------------------------
    // Agent failures
    // -----------------------------------------------------------------------

    @Test
    void tellsTheUserWhenTheAgentFailsWithoutExposingTheError() {
        agentAnswers(AgentRequest.chat(ConversationKey.teams("conv-1"), SessionChannel.TEAMS, "hello"), _ -> { throw new IllegalStateException("provider said: invalid api key sk-123"); });

        controller(ALLOWED_USER).webhook("Bearer t", activity("message", ALLOWED_USER, "hello", "conv-1"));

        ArgumentCaptor<String> message = ArgumentCaptor.forClass(String.class);
        verify(channel, timeout(WAIT_FOR_BACKGROUND_WORK_MILLIS))
                .sendMessage(eq(new TeamsConversationReference(SERVICE_URL, "conv-1")), message.capture());
        assertThat(message.getValue())
                .isEqualTo(TeamsWebhookController.ERROR_MESSAGE)
                .doesNotContain("provider said: invalid api key sk-123");
    }

    private TeamsActivityPayload activity(String type, String fromId, String text, String conversationId) {
        return activity(type, fromId, text, conversationId, "personal");
    }

    private TeamsActivityPayload activity(String type, String fromId, String text, String conversationId,
                                          String conversationType) {
        return new TeamsActivityPayload(type, "activity-1", SERVICE_URL, "msteams", text,
                new TeamsActivityPayload.From(fromId, "Some User", null),
                new TeamsActivityPayload.Conversation(conversationId, conversationType));
    }

    // -----------------------------------------------------------------------
    // /new
    // -----------------------------------------------------------------------

    @Test
    void newStartsANewSessionInsteadOfAskingTheAgent() {
        controller(ALLOWED_USER).webhook("Bearer t", activity("message", ALLOWED_USER, "/new Groceries", "conv-1"));

        verify(channel, timeout(WAIT_FOR_BACKGROUND_WORK_MILLIS))
                .sendMessage(new TeamsConversationReference(SERVICE_URL, "conv-1"), "Started a new conversation.");
        verify(chatSessions).create(ConversationKey.teams("conv-1"), SessionKind.CHAT, SessionChannel.TEAMS, "Groceries");
        verify(agent, never()).respondTo(any(AgentRequest.class));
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
