package ai.javaclaw.channels;

import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

@Service
public class ChannelRegistry {

    private final Map<String, Channel> channels;
    private final AtomicReference<ChannelMessageReceivedEvent> lastChannelMessage;
    private String defaultChannelName;

    public ChannelRegistry() {
        // Keeps registration order, so a removed default falls back to the earliest remaining channel
        this.channels = new LinkedHashMap<>();
        this.lastChannelMessage = new AtomicReference<>();
    }

    public synchronized void registerChannel(Channel channel) {
        channels.put(channel.getName(), channel);
        if (channels.size() == 1) {
            this.defaultChannelName = channel.getName();
        }
    }

    public synchronized void unregisterChannel(Channel channel) {
        channels.remove(channel.getName());
        if (channel.getName().equals(defaultChannelName)) {
            defaultChannelName = channels.keySet().stream().findFirst().orElse(null);
        }
    }

    public synchronized Channel getLatestChannel() {
        if (lastChannelMessage.get() != null) {
            return channels.get(lastChannelMessage.get().getChannel());
        }
        return channels.get(defaultChannelName);
    }

    public synchronized void publishMessageReceivedEvent(ChannelMessageReceivedEvent event) {
        lastChannelMessage.set(event);
    }
}
