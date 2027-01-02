package ai.javaclaw.tools.playwright;

import ai.javaclaw.tools.AutoDiscoveredTool;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;

class PlaywrightAutoConfigurationTests {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(PlaywrightAutoConfiguration.class));

    @Test
    void playwrightToolIsOfferedWhenEnabled() {
        contextRunner
                .withPropertyValues("agent.tools.playwright.enabled=true")
                .run(context -> assertThat(context.getBean("autoDiscoveredPlaywrightBrowserTool", AutoDiscoveredTool.class).tool())
                        .containsInstanceOf(PlaywrightBrowserTool.class));
    }

    @Test
    void playwrightToolIsNotOfferedWhenEnabledIsMissing() {
        contextRunner
                .run(context -> assertThat(context.getBean("autoDiscoveredPlaywrightBrowserTool", AutoDiscoveredTool.class).tool())
                        .isEmpty());
    }

    @Test
    void playwrightToolIsNotOfferedWhenDisabled() {
        contextRunner
                .withPropertyValues("agent.tools.playwright.enabled=false")
                .run(context -> assertThat(context.getBean("autoDiscoveredPlaywrightBrowserTool", AutoDiscoveredTool.class).tool())
                        .isEmpty());
    }
}
