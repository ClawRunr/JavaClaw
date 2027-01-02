package ai.javaclaw.channels.telegram;

import ai.javaclaw.agent.Agent;
import ai.javaclaw.agent.ChatCommands;
import ai.javaclaw.agent.ChatSessions;
import ai.javaclaw.channels.ChannelApprovals;
import ai.javaclaw.channels.ChannelRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.telegram.telegrambots.longpolling.BotSession;
import org.telegram.telegrambots.longpolling.TelegramBotsLongPollingApplication;
import org.telegram.telegrambots.longpolling.exceptions.TelegramApiErrorResponseException;
import org.telegram.telegrambots.longpolling.interfaces.LongPollingUpdateConsumer;
import org.telegram.telegrambots.longpolling.starter.TelegramBotStarterConfiguration;

import java.util.function.Function;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.when;

@ExtendWith(OutputCaptureExtension.class)
class TelegramChannelAutoConfigurationTest {

    private static final String TOKEN = "123456:rejected-token";

    private final ChannelRegistry channelRegistry = new ChannelRegistry();
    private final TelegramBotsLongPollingApplication telegramApplication = mock(TelegramBotsLongPollingApplication.class);

    private final ApplicationContextRunner unconfiguredContextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(TelegramChannelAutoConfiguration.class, TelegramBotStarterConfiguration.class))
            .withBean(Agent.class, () -> mock(Agent.class))
            .withBean(ChatCommands.class, () -> new ChatCommands(mock(ChatSessions.class)))
            .withBean(ChannelApprovals.class, () -> mock(ChannelApprovals.class))
            .withBean(ChannelRegistry.class, () -> channelRegistry)
            // Stands in for the real one, which calls the Telegram API on registration
            .withBean(TelegramBotsLongPollingApplication.class, () -> telegramApplication);

    private final ApplicationContextRunner contextRunner = unconfiguredContextRunner
            .withPropertyValues("agent.channels.telegram.token=" + TOKEN, "agent.channels.telegram.username=allowed_user");

    @Test
    @SuppressWarnings("unchecked")
    void aContextWithoutTelegramSettingsKeepsTheChannelIdle(CapturedOutput output) throws Exception {
        unconfiguredContextRunner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(TelegramChannel.class).isConfigured()).isFalse();
            assertThat(channelRegistry.getLatestChannel()).isNull();
        });

        verify(telegramApplication, never()).registerBot(anyString(), any(Supplier.class), any(Function.class), any(LongPollingUpdateConsumer.class));
        assertThat(output).doesNotContain("Started Telegram integration");
    }

    @Test
    @SuppressWarnings("unchecked")
    void aContextWithBlankTelegramSettingsKeepsTheChannelIdle() throws Exception {
        unconfiguredContextRunner
                .withPropertyValues("agent.channels.telegram.token=", "agent.channels.telegram.username=allowed_user")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBean(TelegramChannel.class).isConfigured()).isFalse();
                    assertThat(channelRegistry.getLatestChannel()).isNull();
                });

        verify(telegramApplication, never()).registerBot(anyString(), any(Supplier.class), any(Function.class), any(LongPollingUpdateConsumer.class));
    }

    @Test
    @SuppressWarnings("unchecked")
    void aContextWithARejectedTokenStillStartsWithoutTheTelegramChannel(CapturedOutput output) throws Exception {
        when(telegramApplication.registerBot(anyString(), any(Supplier.class), any(Function.class), any(LongPollingUpdateConsumer.class)))
                .thenThrow(new TelegramApiErrorResponseException(401, "Unauthorized"));

        contextRunner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(channelRegistry.getLatestChannel()).isNull();
        });

        verify(telegramApplication).registerBot(anyString(), any(Supplier.class), any(Function.class), any(LongPollingUpdateConsumer.class));
        assertThat(output).contains("The Telegram channel could not start")
                .contains("Check the Telegram bot token in settings")
                .doesNotContain("Started Telegram integration")
                .doesNotContain(TOKEN)
                .doesNotContain("rejected-token");
    }

    @Test
    @SuppressWarnings("unchecked")
    void aContextWithAnAcceptedTokenRegistersTheTelegramChannel(CapturedOutput output) throws Exception {
        when(telegramApplication.registerBot(anyString(), any(Supplier.class), any(Function.class), any(LongPollingUpdateConsumer.class)))
                .thenReturn(mock(BotSession.class));

        contextRunner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(channelRegistry.getLatestChannel()).isInstanceOf(TelegramChannel.class);
        });

        verify(telegramApplication).registerBot(anyString(), any(Supplier.class), any(Function.class), any(LongPollingUpdateConsumer.class));
        assertThat(output).contains("Started Telegram integration");
    }
}
