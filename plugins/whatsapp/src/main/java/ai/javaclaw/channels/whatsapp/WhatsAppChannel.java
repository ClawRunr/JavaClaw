package ai.javaclaw.channels.whatsapp;

import ai.javaclaw.agent.Agent;
import ai.javaclaw.agent.AgentRequest;
import ai.javaclaw.agent.ChatCommands;
import ai.javaclaw.agent.ConversationKey;
import ai.javaclaw.agent.SessionChannel;
import ai.javaclaw.channels.Channel;
import ai.javaclaw.channels.ChannelMessageReceivedEvent;
import ai.javaclaw.channels.ChannelApprovals;
import ai.javaclaw.channels.ChannelRegistry;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Puts the agent behind {@link WhatsApp}: it answers what arrives there, and it is where replies
 * to background tasks are delivered.
 */
public class WhatsAppChannel implements Channel {

    static final String CHANNEL_ID = "whatsapp";

    private static final Logger LOGGER = LoggerFactory.getLogger(WhatsAppChannel.class);

    private final boolean enabled;
    private final WhatsApp whatsApp;
    private final ChannelRegistry channelRegistry;
    private final Agent agent;
    private final ChatCommands chatCommands;
    private final ChannelApprovals channelApprovals;

    /** A group's JID ends with this; any other chat is a private one. */
    private static final String GROUP_SUFFIX = "@g.us";

    /** Approval requests go out as plain text, within WhatsApp's message limit. */
    private static final ChannelApprovals.Format REQUEST_FORMAT = ChannelApprovals.Format.plain(4000);

    public WhatsAppChannel(boolean enabled, WhatsApp whatsApp, ChannelRegistry channelRegistry, Agent agent, ChatCommands chatCommands,
                           ChannelApprovals channelApprovals) {
        this.enabled = enabled;
        this.whatsApp = whatsApp;
        this.channelRegistry = channelRegistry;
        this.agent = agent;
        this.chatCommands = chatCommands;
        this.channelApprovals = channelApprovals;
    }

    @Override
    public String getName() {
        return CHANNEL_ID;
    }

    /**
     * Whether WhatsApp is enabled in the settings. Otherwise the channel stays idle: wacli is not started,
     * the channel is not registered and the webhook is not served. Decided at runtime, so a native image
     * built without it can still use WhatsApp.
     */
    public boolean isConfigured() {
        return enabled;
    }

    @PostConstruct
    public void start() {
        if (!enabled || !whatsApp.start()) {
            return;
        }
        whatsApp.registerMessageReceiver(this::onMessage);
        channelRegistry.registerChannel(this);
        LOGGER.info("Started WhatsApp integration via wacli");
    }

    @PreDestroy
    public void stop() {
        if (!enabled) {
            return;
        }
        whatsApp.stop();
        channelRegistry.unregisterChannel(this);
    }

    @Override
    public void sendMessage(String message) {
        whatsApp.sendMessage(message);
    }

    void onMessage(String fromJidId, String message) {
        channelRegistry.publishMessageReceivedEvent(new WhatsAppChannelMessageReceivedEvent(getName(), message, fromJidId));
        try {
            ConversationKey conversation = ConversationKey.whatsApp(fromJidId);
            // Only a private chat with the owner can be asked to approve a tool call; a group cannot
            boolean privateChat = fromJidId != null && !fromJidId.toLowerCase().endsWith(GROUP_SUFFIX);
            ChannelApprovals.Reply reply = channelApprovals
                    .handleCommand(conversation, SessionChannel.WHATSAPP, message, () -> null, REQUEST_FORMAT)
                    .or(() -> chatCommands.handle(conversation, SessionChannel.WHATSAPP, message).map(ChannelApprovals.Reply::of))
                    .orElseGet(() -> {
                        AgentRequest request = AgentRequest.chat(conversation, SessionChannel.WHATSAPP, message);
                        return channelApprovals.respond(privateChat ? request.askingTheOwner() : request, REQUEST_FORMAT);
                    });
            if (!reply.answer().isBlank()) {
                whatsApp.sendMessage(reply.answer());
            }
            reply.requests().forEach(whatsApp::sendMessage);
        } catch (RuntimeException e) {
            LOGGER.error("Failed to handle WhatsApp message for chat '{}'", fromJidId, e);
        }
    }

    static class WhatsAppChannelMessageReceivedEvent extends ChannelMessageReceivedEvent {

        private final String conversationId;

        public WhatsAppChannelMessageReceivedEvent(String channel, String message, String conversationId) {
            super(channel, message);
            this.conversationId = conversationId;
        }

        public String getConversationId() {
            return conversationId;
        }
    }
}
