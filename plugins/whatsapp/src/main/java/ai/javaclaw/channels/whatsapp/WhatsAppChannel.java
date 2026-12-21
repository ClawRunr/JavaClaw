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

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Puts the agent behind {@link WhatsApp}: it answers what arrives there, and it is where replies
 * to background tasks are delivered.
 */
public class WhatsAppChannel implements Channel {

    static final String CHANNEL_ID = "whatsapp";

    private static final Logger LOGGER = LoggerFactory.getLogger(WhatsAppChannel.class);

    private final WhatsApp whatsApp;
    private final ChannelRegistry channelRegistry;
    private final Agent agent;
    private final ChatCommands chatCommands;
    private final ChannelApprovals channelApprovals;

    /** A group's JID ends with this; any other chat is a private one. */
    private static final String GROUP_SUFFIX = "@g.us";

    /** Approval requests go out as plain text, within WhatsApp's message limit. */
    private static final ChannelApprovals.Format REQUEST_FORMAT = ChannelApprovals.Format.plain(4000);

    private static final Pattern APPROVE = Pattern.compile("/approve_[0-9a-f]{6}");

    private static final Pattern DENY = Pattern.compile("/deny_[0-9a-f]{6}");

    /** How many approval requests stay answerable by reaction. */
    private static final int REMEMBERED_REQUESTS = 100;

    /**
     * The commands each sent approval request offered, by message ID. Only the webhook's one worker
     * thread touches it. It is lost on restart; the typed commands still work then.
     */
    private final Map<String, String> requestCommands = new LinkedHashMap<>() {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, String> eldest) {
            return size() > REMEMBERED_REQUESTS;
        }
    };

    public WhatsAppChannel(WhatsApp whatsApp, ChannelRegistry channelRegistry, Agent agent, ChatCommands chatCommands,
                           ChannelApprovals channelApprovals) {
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

    @PostConstruct
    public void start() {
        if (!whatsApp.start()) {
            return;
        }
        whatsApp.registerMessageReceiver(this::onMessage);
        whatsApp.registerReactionReceiver(this::onReaction);
        channelRegistry.registerChannel(this);
        LOGGER.info("Started WhatsApp integration via wacli");
    }

    @PreDestroy
    public void stop() {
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
            reply.requests().forEach(this::sendRequest);
        } catch (RuntimeException e) {
            LOGGER.error("Failed to handle WhatsApp message for chat '{}'", fromJidId, e);
        }
    }

    /** A thumbs up or down on an approval request does what typing its command does. */
    void onReaction(String chatJid, String messageId, String emoji) {
        String commands = requestCommands.get(messageId);
        // A skin tone is added after the thumb, hence the prefix
        Pattern wanted = emoji.startsWith("👍") ? APPROVE : emoji.startsWith("👎") ? DENY : null;
        if (commands == null || wanted == null) {
            return;
        }
        Matcher command = wanted.matcher(commands);
        if (command.find()) {
            onMessage(chatJid, command.group());
        }
    }

    private void sendRequest(String request) {
        // Only the last line: the lines above show the call's arguments, which the model wrote
        String commands = request.substring(request.lastIndexOf('\n') + 1);
        String hint = APPROVE.matcher(commands).find() ? "Or react 👍 to allow, 👎 to deny." : "Or react 👎 to deny.";
        String messageId = whatsApp.sendMessage(request + "\n" + hint);
        if (messageId != null) {
            requestCommands.put(messageId, commands);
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
