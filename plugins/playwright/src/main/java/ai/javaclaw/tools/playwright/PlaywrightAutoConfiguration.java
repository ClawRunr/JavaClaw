package ai.javaclaw.tools.playwright;

import ai.javaclaw.tools.AutoDiscoveredTool;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.context.annotation.Bean;

@AutoConfiguration
public class PlaywrightAutoConfiguration {

    /**
     * Checks the setting at runtime, so a native image built without it can still use Playwright.
     * Compared like {@code @ConditionalOnProperty(havingValue = "true")} did.
     */
    @Bean
    public AutoDiscoveredTool<PlaywrightBrowserTool> autoDiscoveredPlaywrightBrowserTool(PlaywrightBrowserTool playwrightBrowserTool,
                                                                                         @Value("${agent.tools.playwright.enabled:false}") String enabled) {
        if (!"true".equalsIgnoreCase(enabled)) {
            return AutoDiscoveredTool.notConfigured();
        }
        return AutoDiscoveredTool.of(playwrightBrowserTool);
    }

    /** Starts nothing until its first call, so it costs nothing while Playwright is not enabled. */
    @Bean(destroyMethod = "close")
    public PlaywrightBrowserTool playwrightBrowserTool(@Value("${agent.tools.playwright.headless:true}") boolean headless) {
        return PlaywrightBrowserTool.builder().headless(headless).build();
    }
}
