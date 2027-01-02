package ai.javaclaw.channels.teams;

import ai.javaclaw.channels.ChannelRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class TeamsChannelTest {

    @Mock
    private BotFrameworkTokenProvider tokenProvider;

    @Mock
    private HttpClient httpClient;

    @Mock
    private HttpResponse<String> httpResponse;

    @Mock
    private ChannelRegistry channelRegistry;

    private TeamsChannel channel;

    @BeforeEach
    void setUp() {
        channel = new TeamsChannel(true, tokenProvider, httpClient, channelRegistry);
    }

    @Test
    void anIdleChannelDoesNotRegister() {
        TeamsChannel idle = new TeamsChannel(false, tokenProvider, httpClient, channelRegistry);

        assertThat(idle.isConfigured()).isFalse();
        verify(channelRegistry, never()).registerChannel(idle);
    }

    @Test
    void registersItselfAsChannelOnConstruction() {
        verify(channelRegistry).registerChannel(channel);
        assertThat(channel.getName()).isEqualTo("teams");
    }

    @Test
    void sendMessageDoesNothingWhenNoConversationKnownYet() {
        // No activity has been received yet, so there is no known conversation to reply to
        channel.sendMessage("hello");

        verifyNoInteractions(httpClient);
    }

    @Test
    void sendMessageDoesNothingForBlankMessage() {
        channel.updateConversationReference(
                new TeamsConversationReference("https://smba.trafficmanager.net/amer/", "conv-1"));

        channel.sendMessage("   ");

        verifyNoInteractions(httpClient);
    }

    @Test
    void sendMessagePostsActivityToConnectorApiWithBearerToken() throws Exception {
        when(tokenProvider.getToken()).thenReturn("tok-123");
        when(httpResponse.statusCode()).thenReturn(200);
        when(httpClient.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
                .thenReturn(httpResponse);

        channel.updateConversationReference(
                new TeamsConversationReference("https://smba.trafficmanager.net/amer", "conv-1"));

        channel.sendMessage("hi there");

        ArgumentCaptor<HttpRequest> captor = ArgumentCaptor.forClass(HttpRequest.class);
        verify(httpClient).send(captor.capture(), any(HttpResponse.BodyHandler.class));
        HttpRequest sent = captor.getValue();

        assertThat(sent.uri().toString())
                .isEqualTo("https://smba.trafficmanager.net/amer/v3/conversations/conv-1/activities");
        assertThat(sent.headers().firstValue("Authorization")).contains("Bearer tok-123");
    }

    @Test
    void sendMessageDoesNotThrowWhenConnectorApiReturnsError() throws Exception {
        when(tokenProvider.getToken()).thenReturn("tok-123");
        when(httpResponse.statusCode()).thenReturn(500);
        when(httpResponse.body()).thenReturn("boom");
        when(httpClient.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
                .thenReturn(httpResponse);

        channel.updateConversationReference(new TeamsConversationReference("https://smba.example/", "conv-1"));

        channel.sendMessage("hi there"); // must be handled internally (logged), never thrown
    }

    @Test
    void sendMessageWithReferencePostsToThatConversationNotTheLastKnownOne() throws Exception {
        when(tokenProvider.getToken()).thenReturn("tok-123");
        when(httpResponse.statusCode()).thenReturn(200);
        when(httpClient.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
                .thenReturn(httpResponse);

        channel.updateConversationReference(new TeamsConversationReference("https://smba.example/", "latest-conv"));

        channel.sendMessage(new TeamsConversationReference("https://smba.example/", "original-conv"), "hi there");

        ArgumentCaptor<HttpRequest> captor = ArgumentCaptor.forClass(HttpRequest.class);
        verify(httpClient).send(captor.capture(), any(HttpResponse.BodyHandler.class));
        assertThat(captor.getValue().uri().toString())
                .isEqualTo("https://smba.example/v3/conversations/original-conv/activities");
    }

    @Test
    void sendMessageWithReferenceDoesNothingForBlankMessage() {
        channel.sendMessage(new TeamsConversationReference("https://smba.example/", "conv-1"), " ");

        verifyNoInteractions(httpClient, tokenProvider);
    }
}
