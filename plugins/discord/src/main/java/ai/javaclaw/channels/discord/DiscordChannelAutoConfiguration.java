package ai.javaclaw.channels.discord;

import ai.javaclaw.agent.Agent;
import ai.javaclaw.agent.ChatCommands;
import ai.javaclaw.channels.ChannelApprovals;
import ai.javaclaw.channels.ChannelRegistry;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.JDABuilder;
import net.dv8tion.jda.api.requests.GatewayIntent;
import net.dv8tion.jda.api.utils.MemberCachePolicy;
import net.dv8tion.jda.api.utils.cache.CacheFlag;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;

import java.util.EnumSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.Supplier;

@AutoConfiguration
public class DiscordChannelAutoConfiguration {

    private static final Logger LOGGER = LoggerFactory.getLogger(DiscordChannelAutoConfiguration.class);

    /** Always created; it stays idle when the token or allowed user is missing (see {@link DiscordChannel#isConfigured()}). */
    @Bean
    @ConditionalOnMissingBean
    public DiscordChannel discordChannel(@Value("${agent.channels.discord.token:}") String token,
                                         @Value("${agent.channels.discord.allowed-user:}") String allowedUser,
                                         Agent agent,
                                         ChatCommands chatCommands,
                                         ChannelApprovals channelApprovals,
                                         ChannelRegistry channelRegistry) {
        return new DiscordChannel(token, allowedUser, agent, chatCommands, channelApprovals, channelRegistry);
    }

    /**
     * Logs in off the startup thread. JDA checks the token with a blocking call to Discord, so a rejected token
     * failed startup and no network blocked it. Closing the returned handle shuts JDA down. An idle channel
     * does not log in.
     */
    @Bean
    @ConditionalOnMissingBean(JDA.class)
    public AutoCloseable discordConnection(@Value("${agent.channels.discord.token:}") String token,
                                           DiscordChannel discordChannel,
                                           ChannelRegistry channelRegistry) {
        if (!discordChannel.isConfigured()) {
            return () -> {};
        }
        return connect(() -> JDABuilder.createLight(token,
                        GatewayIntent.GUILD_MESSAGES,
                        GatewayIntent.DIRECT_MESSAGES,
                        GatewayIntent.MESSAGE_CONTENT)
                .disableCache(EnumSet.allOf(CacheFlag.class))
                .setMemberCachePolicy(MemberCachePolicy.NONE)
                .addEventListeners(discordChannel)
                .build(), discordChannel, channelRegistry);
    }

    static AutoCloseable connect(Supplier<JDA> login, DiscordChannel discordChannel, ChannelRegistry channelRegistry) {
        CompletableFuture<JDA> jda = CompletableFuture.supplyAsync(login, task -> Thread.ofVirtual().name("discord-login").start(task));
        jda.whenComplete((connected, failure) -> {
            if (failure == null) {
                LOGGER.info("Started Discord integration");
                return;
            }
            Throwable cause = failure instanceof CompletionException && failure.getCause() != null ? failure.getCause() : failure;
            // Only the exception type, never its message, so the token cannot end up in the log
            LOGGER.error("The Discord channel could not start ({}): Discord rejected the bot or could not be reached. "
                    + "Check the Discord bot token in settings. JavaClaw keeps running without Discord.", cause.getClass().getSimpleName());
            channelRegistry.unregisterChannel(discordChannel);
        });
        return () -> jda.thenAccept(JDA::shutdown);
    }
}
