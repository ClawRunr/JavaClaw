package ai.javaclaw.channels.whatsapp;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * One message, as {@code wacli sync} posts it to our webhook. wacli sends more fields than these;
 * the ones we do not bind are ignored.
 */
public record WacliWebhookPayload(
        @JsonProperty("Chat") String chat,
        @JsonProperty("ID") String id,
        @JsonProperty("SenderJID") String senderJid,
        @JsonProperty("FromMe") boolean fromMe,
        @JsonProperty("Text") String text,
        @JsonProperty("PushName") String pushName,
        @JsonProperty("Timestamp") String timestamp,
        @JsonProperty("ReactionToID") String reactionToId,
        @JsonProperty("ReactionEmoji") String reactionEmoji) {

    /** A message that is not a reaction. */
    public WacliWebhookPayload(String chat, String id, String senderJid, boolean fromMe, String text, String pushName,
                               String timestamp) {
        this(chat, id, senderJid, fromMe, text, pushName, timestamp, null, null);
    }
}
