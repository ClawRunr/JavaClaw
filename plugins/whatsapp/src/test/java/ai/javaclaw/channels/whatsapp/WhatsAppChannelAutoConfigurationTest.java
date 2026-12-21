package ai.javaclaw.channels.whatsapp;

import ai.javaclaw.agent.Agent;
import ai.javaclaw.agent.ChatCommands;
import ai.javaclaw.agent.ChatSessions;
import ai.javaclaw.channels.ChannelApprovals;
import ai.javaclaw.channels.ChannelRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class WhatsAppChannelAutoConfigurationTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(WhatsAppChannelAutoConfiguration.class))
            // Stands in for the real one, which runs wacli when the channel starts
            .withBean(WhatsApp.class, () -> mock(WhatsApp.class))
            .withBean(Agent.class, () -> mock(Agent.class))
            .withBean(ChatCommands.class, () -> new ChatCommands(mock(ChatSessions.class)))
            .withBean(ChannelApprovals.class, () -> mock(ChannelApprovals.class))
            .withBean(ChannelRegistry.class, ChannelRegistry::new);

    @ParameterizedTest(name = "enabled={0}")
    @CsvSource({"true, true", "TRUE, true", "false, false", "yes, false"})
    void theChannelIsConfiguredOnlyWhenEnabledIsTrue(String enabled, boolean configured) {
        contextRunner
                .withPropertyValues("agent.channels.whatsapp.enabled=" + enabled)
                .run(context -> assertThat(context.getBean(WhatsAppChannel.class).isConfigured()).isEqualTo(configured));
    }

    @Test
    void theChannelIsIdleWithoutTheSetting() {
        contextRunner.run(context -> assertThat(context.getBean(WhatsAppChannel.class).isConfigured()).isFalse());
    }
}
