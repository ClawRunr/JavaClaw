package ai.javaclaw.channels.telegram;


import ai.javaclaw.agent.Agent;
import ai.javaclaw.agent.ChatCommands;
import ai.javaclaw.channels.ChannelApprovals;
import ai.javaclaw.channels.ChannelRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.telegram.telegrambots.longpolling.TelegramBotsLongPollingApplication;
import org.telegram.telegrambots.longpolling.starter.SpringLongPollingBot;
import org.telegram.telegrambots.longpolling.starter.TelegramBotInitializer;
import org.telegram.telegrambots.longpolling.starter.TelegramBotStarterConfiguration;
import org.telegram.telegrambots.meta.TelegramUrl;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;

import java.util.Collections;
import java.util.List;

// Before the starter, so its @ConditionalOnMissingBean initializer backs off for the one below
@AutoConfiguration(before = TelegramBotStarterConfiguration.class)
public class TelegramChannelAutoConfiguration {

    private static final Logger LOGGER = LoggerFactory.getLogger(TelegramChannelAutoConfiguration.class);

    /** Always created; it stays idle when the token or username is missing (see {@link TelegramChannel#isConfigured()}). */
    @Bean
    @ConditionalOnMissingBean
    public TelegramChannel telegramChannel(@Value("${agent.channels.telegram.token:}") String botToken,
                                           @Value("${agent.channels.telegram.username:}") String allowedUsername,
                                           Agent agent,
                                           ChatCommands chatCommands,
                                           ChannelApprovals channelApprovals,
                                           ChannelRegistry channelRegistry) {
        return new TelegramChannel(botToken, allowedUsername, agent, chatCommands, channelApprovals, channelRegistry);
    }

    /**
     * Replaces the telegrambots starter's initializer (same condition as its configuration). That one registers
     * the bot during startup and fails the whole context when Telegram rejects it, so a wrong token kept
     * JavaClaw from starting at all. It registers only configured Telegram channels, so an idle one never polls.
     */
    @Bean
    @ConditionalOnProperty(prefix = "telegrambots", name = "enabled", havingValue = "true", matchIfMissing = true)
    public TelegramBotInitializer telegramBotInitializer(TelegramBotsLongPollingApplication telegramBotsApplication,
                                                         ObjectProvider<List<SpringLongPollingBot>> longPollingBots,
                                                         ObjectProvider<TelegramUrl> telegramUrl,
                                                         ObjectProvider<TelegramChannel> telegramChannel,
                                                         ChannelRegistry channelRegistry) {
        List<SpringLongPollingBot> bots = longPollingBots.getIfAvailable(Collections::emptyList).stream()
                .filter(bot -> !(bot instanceof TelegramChannel channel) || channel.isConfigured())
                .toList();
        return new TelegramBotInitializer(telegramBotsApplication,
                bots,
                telegramUrl.getIfAvailable(() -> TelegramUrl.DEFAULT_URL)) {
            @Override
            public void afterPropertiesSet() {
                try {
                    super.afterPropertiesSet();
                    telegramChannel.stream()
                            .filter(TelegramChannel::isConfigured)
                            .forEach(_ -> LOGGER.info("Started Telegram integration"));
                } catch (RuntimeException e) {
                    if (!(e.getCause() instanceof TelegramApiException cause)) {
                        throw e;
                    }
                    // Only the exception type: messages from the HTTP client may contain the request URL, and with it the token
                    LOGGER.error("The Telegram channel could not start ({}): Telegram rejected the bot or could not be reached. "
                            + "Check the Telegram bot token in settings. JavaClaw keeps running without Telegram.", cause.getClass().getSimpleName());
                    telegramChannel.ifAvailable(channelRegistry::unregisterChannel);
                }
            }
        };
    }
}
