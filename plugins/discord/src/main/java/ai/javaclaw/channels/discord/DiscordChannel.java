package ai.javaclaw.channels.discord;

import ai.javaclaw.agent.Agent;
import ai.javaclaw.agent.AgentRequest;
import ai.javaclaw.agent.ChatCommands;
import ai.javaclaw.agent.ConversationKey;
import ai.javaclaw.agent.SessionChannel;
import ai.javaclaw.channels.Channel;
import ai.javaclaw.channels.ChannelMessageReceivedEvent;
import ai.javaclaw.channels.ChannelApprovals;
import ai.javaclaw.channels.ChannelRegistry;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.User;
import net.dv8tion.jda.api.entities.channel.ChannelType;
import net.dv8tion.jda.api.entities.channel.middleman.MessageChannel;
import net.dv8tion.jda.api.events.message.MessageReceivedEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import org.jetbrains.annotations.NotNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import static java.util.Optional.ofNullable;
import static java.util.regex.Pattern.quote;

public class DiscordChannel extends ListenerAdapter implements Channel {

    private static final Logger log = LoggerFactory.getLogger(DiscordChannel.class);

    private final String token;
    private final String allowedUserId;
    private final Agent agent;
    private final ChatCommands chatCommands;
    private final ChannelApprovals channelApprovals;
    private final ChannelRegistry channelRegistry;
    private volatile MessageChannel lastChannel;

    /** Approval requests go out as Discord Markdown with its formatting escaped, within Discord's limit. */
    private static final ChannelApprovals.Format REQUEST_FORMAT = ChannelApprovals.Format.markdown(2000);

    public DiscordChannel(String token, String allowedUserId, Agent agent, ChatCommands chatCommands, ChannelApprovals channelApprovals,
                          ChannelRegistry channelRegistry) {
        this.token = token;
        this.allowedUserId = normalizeUserId(allowedUserId);
        this.agent = agent;
        this.chatCommands = chatCommands;
        this.channelApprovals = channelApprovals;
        this.channelRegistry = channelRegistry;
        if (isConfigured()) {
            channelRegistry.registerChannel(this);
        }
    }

    /**
     * Whether the bot token and the allowed user are set. Without them the channel stays idle: it is not
     * registered and does not log in. Decided at runtime, so a native image built without them can still
     * use Discord.
     */
    public boolean isConfigured() {
        return token != null && !token.isBlank() && allowedUserId != null && !allowedUserId.isBlank();
    }

    @Override
    public void onMessageReceived(@NotNull MessageReceivedEvent event) {
        if (!shouldHandle(event)) {
            return;
        }

        String userId = normalizeUserId(event.getAuthor().getId());
        MessageChannel channel = event.getChannel();
        String content = normalizeText(event.getJDA(), event.getMessage(), event.isFromGuild());

        if (content == null) {
            return;
        }

        if (!isAllowedUser(userId)) {
            log.warn("Ignoring Discord message from unauthorized user '{}'", userId);
            reply(channel, "I'm sorry, I don't accept instructions from you.");
            return;
        }

        lastChannel = channel;
        channelRegistry.publishMessageReceivedEvent(new ChannelMessageReceivedEvent(getName(), content));
        ConversationKey conversation = ConversationKey.discord(channel.getId());
        // Only a DM with the owner can be asked to approve a tool call; a server channel cannot
        boolean privateChat = event.isFromType(ChannelType.PRIVATE);
        ChannelApprovals.Reply response = channelApprovals
                .handleCommand(conversation, SessionChannel.DISCORD, content, () -> null, REQUEST_FORMAT)
                .or(() -> chatCommands.handle(conversation, SessionChannel.DISCORD, content).map(ChannelApprovals.Reply::of))
                .orElseGet(() -> {
                    AgentRequest request = AgentRequest.chat(conversation, SessionChannel.DISCORD, content);
                    return channelApprovals.respond(privateChat ? request.askingTheOwner() : request, REQUEST_FORMAT);
                });
        if (!response.answer().isBlank()) {
            reply(channel, response.answer());
        }
        response.requests().forEach(request -> reply(channel, request));
    }

    @Override
    public void sendMessage(String message) {
        MessageChannel channel = lastChannel;
        if (channel == null) {
            log.error("No known Discord channel, cannot send message '{}'", message);
            return;
        }
        reply(channel, message);
    }

    private boolean shouldHandle(MessageReceivedEvent event) {
        User author = event.getAuthor();
        if (author.isBot() || event.isWebhookMessage()) {
            return false;
        }
        return event.isFromType(ChannelType.PRIVATE)
                || event.getMessage().getMentions().isMentioned(event.getJDA().getSelfUser());
    }

    private boolean isAllowedUser(String userId) {
        return userId != null && userId.equalsIgnoreCase(allowedUserId);
    }

    private static void reply(MessageChannel channel, String text) {
        channel.sendMessage(text).queue();
    }

    private static String normalizeText(JDA jda, Message message, boolean guildMessage) {
        String content = message.getContentRaw();
        if (content == null) {
            return null;
        }
        if (guildMessage) {
            String mention = ofNullable(jda.getSelfUser()).map(User::getAsMention).orElse("");
            content = content.replaceFirst("^\\s*" + quote(mention) + "\\s*", "");
        }
        content = content.trim();
        return content.isBlank() ? null : content;
    }

    private static String normalizeUserId(String userId) {
        if (userId == null) {
            return null;
        }
        String normalized = userId.trim();
        if (normalized.startsWith("<@") && normalized.endsWith(">")) {
            normalized = normalized.substring(2, normalized.length() - 1);
            if (normalized.startsWith("!")) {
                normalized = normalized.substring(1);
            }
        }
        return normalized.isBlank() ? null : normalized;
    }
}
