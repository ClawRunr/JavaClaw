package ai.javaclaw.tools.search;

import org.springframework.ai.chat.client.advisor.toolsearch.ToolSearchToolCallingAdvisor;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.tool.toolsearch.ToolIndex;
import org.springframework.ai.tool.toolsearch.index.lucene.LuceneToolIndex;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;

/**
 * Tool search's beans always exist, because a native image decides when it is built which beans exist. They are
 * lazy: {@code MainChatClientProvider} creates them only when {@code javaclaw.tools.dynamic-discovery.enabled} is
 * on when the app starts, so the Lucene index is not built while tool search is off.
 */
@Configuration
@EnableConfigurationProperties(DynamicToolDiscoveryProperties.class)
public class DynamicToolDiscoveryConfiguration {

    @Bean(destroyMethod = "close")
    @Lazy
    public LuceneToolIndex toolIndex(DynamicToolDiscoveryProperties properties) {
        return new LuceneToolIndex(properties.luceneMinScoreThreshold());
    }

    @Bean
    @Lazy
    public ToolSearchToolCallingAdvisor toolSearchToolCallingAdvisor(ToolIndex toolIndex,
                                                                     DynamicToolDiscoveryProperties properties,
                                                                     ToolCallingManager toolCallingManager) {
        // The main agent's manager: with tool search on, tool approval still applies
        return ToolSearchToolCallingAdvisor.builder()
                .toolCallingManager(toolCallingManager)
                .toolIndex(toolIndex)
                .maxResults(properties.maxResults())
                .build();
    }
}
