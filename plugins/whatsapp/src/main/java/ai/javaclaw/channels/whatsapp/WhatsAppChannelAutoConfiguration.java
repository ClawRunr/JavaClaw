package ai.javaclaw.channels.whatsapp;

import ai.javaclaw.agent.Agent;
import ai.javaclaw.agent.ChatCommands;
import ai.javaclaw.channels.ChannelApprovals;
import ai.javaclaw.channels.ChannelRegistry;
import ai.javaclaw.cli.CliRunner;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

@AutoConfiguration
@EnableConfigurationProperties(WhatsAppProperties.class)
public class WhatsAppChannelAutoConfiguration {

    /**
     * Always available, because onboarding uses it to check the wacli setup. It does nothing until
     * {@link WhatsApp#start()} is called, which only {@link WhatsAppChannel} does.
     */
    @Bean
    @ConditionalOnMissingBean
    public WhatsApp whatsApp(WhatsAppProperties properties, CliRunner cliRunner,
                             @Value("${server.port:8080}") int webhookPort) {
        String webhookUrl = "http://localhost:" + webhookPort + WhatsAppWebhookController.PATH;
        return new WhatsApp(properties.getAllowedChatJid(), cliRunner, webhookUrl);
    }

    /**
     * Always created; it stays idle unless {@code agent.channels.whatsapp.enabled} is {@code true}, compared
     * like {@code @ConditionalOnProperty(havingValue = "true")} did (see {@link WhatsAppChannel#isConfigured()}).
     */
    @Bean
    @ConditionalOnMissingBean
    public WhatsAppChannel whatsAppChannel(@Value("${agent.channels.whatsapp.enabled:false}") String enabled,
                                           WhatsApp whatsApp, ChannelRegistry channelRegistry, Agent agent,
                                           ChatCommands chatCommands, ChannelApprovals channelApprovals) {
        return new WhatsAppChannel("true".equalsIgnoreCase(enabled), whatsApp, channelRegistry, agent, chatCommands, channelApprovals);
    }
}
