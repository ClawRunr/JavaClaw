package ai.javaclaw.tools.brave;

import ai.javaclaw.tools.AutoDiscoveredTool;
import org.springaicommunity.agent.tools.BraveWebSearchTool;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.context.annotation.Bean;

@AutoConfiguration
public class BraveWebSearchAutoConfiguration {

    /** Checks the API key at runtime, so a native image built without one can still use Brave. */
    @Bean
    public AutoDiscoveredTool<BraveWebSearchTool> autoDiscoveredBraveWebSearchTool(@Value("${agent.browser.brave.api-key:}") String braveApiKey) {
        if (braveApiKey.isBlank()) {
            return AutoDiscoveredTool.notConfigured();
        }
        return AutoDiscoveredTool.of(BraveWebSearchTool.builder(braveApiKey).resultCount(15).build());
    }
}
