package ai.javaclaw.tools.brave;

import ai.javaclaw.tools.AutoDiscoveredTool;
import org.junit.jupiter.api.Test;
import org.springaicommunity.agent.tools.BraveWebSearchTool;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;

class BraveWebSearchAutoConfigurationTests {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(BraveWebSearchAutoConfiguration.class));

    @Test
    void braveToolIsOfferedWhenApiKeyIsSet() {
        contextRunner
                .withPropertyValues("agent.browser.brave.api-key=test-key")
                .run(context -> assertThat(context.getBean("autoDiscoveredBraveWebSearchTool", AutoDiscoveredTool.class).tool())
                        .containsInstanceOf(BraveWebSearchTool.class));
    }

    @Test
    void braveToolIsNotOfferedWhenApiKeyIsMissing() {
        contextRunner
                .run(context -> assertThat(context.getBean("autoDiscoveredBraveWebSearchTool", AutoDiscoveredTool.class).tool())
                        .isEmpty());
    }

    @Test
    void braveToolIsNotOfferedWhenApiKeyIsBlank() {
        contextRunner
                .withPropertyValues("agent.browser.brave.api-key=")
                .run(context -> assertThat(context.getBean("autoDiscoveredBraveWebSearchTool", AutoDiscoveredTool.class).tool())
                        .isEmpty());
    }
}
