package ai.javaclaw.channels.discord;

import ai.javaclaw.agent.Agent;
import ai.javaclaw.agent.ChatCommands;
import ai.javaclaw.agent.ChatSessions;
import ai.javaclaw.channels.ChannelApprovals;
import ai.javaclaw.channels.ChannelRegistry;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.exceptions.InvalidTokenException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

@ExtendWith(OutputCaptureExtension.class)
class DiscordChannelAutoConfigurationTest {

    private static final Duration TIMEOUT = Duration.ofSeconds(10);

    private final ChannelRegistry channelRegistry = new ChannelRegistry();
    private final DiscordChannel channel = new DiscordChannel("123", mock(Agent.class), new ChatCommands(mock(ChatSessions.class)), mock(ChannelApprovals.class), channelRegistry);

    @Test
    void aRejectedTokenUnregistersTheChannelAndLogsOneErrorWithoutTheToken(CapturedOutput output) {
        DiscordChannelAutoConfiguration.connect(() -> {
            throw new InvalidTokenException();
        }, channel, channelRegistry);

        await().atMost(TIMEOUT).until(() -> channelRegistry.getLatestChannel() == null);
        assertThat(output).contains("The Discord channel could not start (InvalidTokenException)")
                .contains("Check the Discord bot token in settings")
                .doesNotContain("Started Discord integration");
    }

    @Test
    void aFailureMessageIsNeverLogged(CapturedOutput output) {
        DiscordChannelAutoConfiguration.connect(() -> {
            throw new IllegalStateException("request to Discord with token secret-discord-token failed");
        }, channel, channelRegistry);

        await().atMost(TIMEOUT).until(() -> channelRegistry.getLatestChannel() == null);
        assertThat(output).contains("The Discord channel could not start (IllegalStateException)")
                .doesNotContain("secret-discord-token");
    }

    @Test
    void anUnreachableDiscordDoesNotBlockStartup() throws Exception {
        CountDownLatch networkBack = new CountDownLatch(1);

        AutoCloseable connection = assertTimeoutPreemptively(Duration.ofSeconds(5), () ->
                DiscordChannelAutoConfiguration.connect(() -> {
                    try {
                        networkBack.await(30, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    throw new IllegalStateException("no network");
                }, channel, channelRegistry));

        assertThat(channelRegistry.getLatestChannel()).isSameAs(channel);
        networkBack.countDown();
        await().atMost(TIMEOUT).until(() -> channelRegistry.getLatestChannel() == null);
        connection.close();
    }

    @Test
    void aSuccessfulLoginKeepsTheChannelAndClosingShutsJdaDown(CapturedOutput output) throws Exception {
        JDA jda = mock(JDA.class);

        AutoCloseable connection = DiscordChannelAutoConfiguration.connect(() -> jda, channel, channelRegistry);

        await().atMost(TIMEOUT).until(() -> output.toString().contains("Started Discord integration"));
        assertThat(channelRegistry.getLatestChannel()).isSameAs(channel);
        connection.close();
        verify(jda).shutdown();
    }
}
