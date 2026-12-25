package ai.javaclaw.channels.teams;

import ai.javaclaw.channels.ChannelRegistry;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

import java.net.http.HttpClient;

@AutoConfiguration
@EnableConfigurationProperties(TeamsProperties.class)
public class TeamsChannelAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public BotFrameworkTokenProvider botFrameworkTokenProvider(TeamsProperties properties) {
        return new BotFrameworkTokenProvider(properties, HttpClient.newHttpClient());
    }

    @Bean
    @ConditionalOnMissingBean
    public BotFrameworkJwtValidator botFrameworkJwtValidator(TeamsProperties properties) {
        return new BotFrameworkJwtValidator(properties);
    }

    /**
     * Always created; it stays idle unless {@code agent.channels.teams.enabled} is {@code true}, compared
     * like {@code @ConditionalOnProperty(havingValue = "true")} did (see {@link TeamsChannel#isConfigured()}).
     */
    @Bean
    @ConditionalOnMissingBean
    public TeamsChannel teamsChannel(@Value("${agent.channels.teams.enabled:false}") String enabled,
                                     BotFrameworkTokenProvider tokenProvider, ChannelRegistry channelRegistry) {
        return new TeamsChannel("true".equalsIgnoreCase(enabled), tokenProvider, channelRegistry);
    }
}
