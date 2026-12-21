package ai.javaclaw.channels.teams;

import ai.javaclaw.channels.ChannelRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;

class TeamsChannelAutoConfigurationTest {

    private final ChannelRegistry channelRegistry = new ChannelRegistry();

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(TeamsChannelAutoConfiguration.class))
            .withBean(ChannelRegistry.class, () -> channelRegistry);

    @ParameterizedTest(name = "enabled={0}")
    @CsvSource({"true, true", "TRUE, true", "false, false", "yes, false"})
    void theChannelIsConfiguredOnlyWhenEnabledIsTrue(String enabled, boolean configured) {
        contextRunner
                .withPropertyValues("agent.channels.teams.enabled=" + enabled)
                .run(context -> {
                    assertThat(context.getBean(TeamsChannel.class).isConfigured()).isEqualTo(configured);
                    assertThat(channelRegistry.getLatestChannel() != null).isEqualTo(configured);
                });
    }

    @Test
    void theChannelIsIdleWithoutTheSetting() {
        contextRunner.run(context -> {
            assertThat(context.getBean(TeamsChannel.class).isConfigured()).isFalse();
            assertThat(channelRegistry.getLatestChannel()).isNull();
        });
    }
}
