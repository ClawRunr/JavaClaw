package ai.javaclaw.channels;

import ai.javaclaw.agent.Agent;
import ai.javaclaw.agent.AgentEvent;
import ai.javaclaw.agent.AgentRequest;
import ai.javaclaw.agent.ChatSessions;
import ai.javaclaw.agent.ConversationKey;
import ai.javaclaw.agent.PendingToolCall;
import ai.javaclaw.agent.SessionChannel;
import ai.javaclaw.agent.SessionKind;
import ai.javaclaw.agent.ToolApprovals;
import ai.javaclaw.agent.ToolDecision;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Tool approval in the private chat of a messaging channel. A channel answers the owner's messages
 * through {@link #respond}; when the request may ask ({@link AgentRequest#canAsk()}, which the
 * channel sets for a private chat with the owner only), a turn that parks sends one request per
 * waiting call:
 * <pre>
 * JavaClaw wants to run WebFetch
 *   url: https://example.com/page
 * /approve_a1b2c3   /deny_a1b2c3
 * </pre>
 * The owner answers with {@code /approve_<id>} or {@code /deny_<id>} ({@link #handleCommand}),
 * which resumes the turn as the web chat's buttons do. The id is derived from the tool call's key
 * ({@link #shortId}), so nothing is kept in memory and it works after a restart; it only matches a
 * call the chat's active session waits on. Lasting decisions ("Always") are not offered here.
 */
@Component
public class ChannelApprovals {

    /** The reply to a command whose id matches no call the chat waits on. */
    public static final String NO_PENDING = "No pending approval with that id.";

    /** Added to a request whose arguments are not all shown; it then offers only the deny command. */
    public static final String NOT_IN_FULL = "Not shown in full. Approve from the web chat to see everything.";

    /** The longest argument value a request shows. */
    static final int VALUE_LIMIT = 300;

    /** {@code /approve_<id>} or {@code /deny_<id>}, optionally addressed to a bot ({@code /deny_a1b2c3@bot}). */
    private static final Pattern COMMAND = Pattern.compile("/(approve|deny)_([0-9a-f]{6})(?:@(\\S+))?", Pattern.CASE_INSENSITIVE);

    /** Control characters, and characters that reorder or hide text (bidi overrides and isolates, marks). */
    private static final Pattern UNSAFE = Pattern.compile("[\\p{Cc}\\u200B-\\u200F\\u202A-\\u202E\\u2060-\\u2064\\u2066-\\u2069\\u061C\\uFEFF]");

    private static final JsonMapper JSON = JsonMapper.shared();

    /** Markdown's inline formatting characters, and the backslash that escapes them. */
    private static final Pattern MARKDOWN_SPECIAL = Pattern.compile("([\\\\`*_~|>\\[\\]])");

    /**
     * How a channel shows text: its message size limit, and how it escapes text so it is shown as
     * written. The limit applies after escaping.
     */
    public record Format(int limit, UnaryOperator<String> escape) {

        /** Text sent as is. */
        public static Format plain(int limit) {
            return new Format(limit, UnaryOperator.identity());
        }

        /**
         * Text sent as Markdown that a backslash escapes (Discord): its inline formatting characters
         * are escaped, so text such as {@code /approve_a1b2c3} is shown as written.
         */
        public static Format markdown(int limit) {
            return new Format(limit, text -> MARKDOWN_SPECIAL.matcher(text).replaceAll("\\\\$1"));
        }
    }

    /**
     * What to send back for a message: the answer, if it has text, and then one request per call
     * the turn now waits on, each a message of its own.
     *
     * @param answer   the answer's text; empty when there is none
     * @param requests the approval requests, already formatted for the channel
     */
    public record Reply(String answer, List<String> requests) {

        /** The answer alone. */
        public static Reply of(String answer) {
            return new Reply(answer == null ? "" : answer, List.of());
        }
    }

    private final Agent agent;
    private final ChatSessions chatSessions;
    private final ToolApprovals approvals;

    public ChannelApprovals(Agent agent, ChatSessions chatSessions, ToolApprovals approvals) {
        this.agent = agent;
        this.chatSessions = chatSessions;
        this.approvals = approvals;
    }

    /**
     * Answers a message. Where the request may ask the owner, a call that needs approval leaves the
     * turn waiting and the reply carries a request for it; anywhere else the call is denied right
     * away and the reply is the whole answer.
     *
     * @throws IllegalStateException if the answer failed
     */
    public Reply respond(AgentRequest request, Format format) {
        if (!request.canAsk()) {
            return Reply.of(agent.respondTo(request));
        }
        Collected collected = new Collected();
        agent.respondTo(request, collected::accept);
        return collected.reply(format);
    }

    /**
     * Runs {@code text} if it is an approval command for this bot: {@code /approve_<id>} or
     * {@code /deny_<id>}. The id must match a call the conversation's active session waits on;
     * otherwise the reply is {@link #NO_PENDING} and nothing runs.
     *
     * @param botName this bot's user name, looked up only for a command addressed to a bot; a
     *                command addressed to another bot is not one
     * @return the reply, empty if {@code text} is not an approval command and goes on as a message
     */
    public Optional<Reply> handleCommand(ConversationKey conversation, SessionChannel channel, String text,
                                         Supplier<String> botName, Format format) {
        if (text == null) {
            return Optional.empty();
        }
        Matcher command = COMMAND.matcher(text.strip());
        if (!command.matches() || !isForThisBot(command.group(3), botName)) {
            return Optional.empty();
        }
        boolean approve = command.group(1).equalsIgnoreCase("approve");
        String id = command.group(2).toLowerCase();
        String sessionId = chatSessions.active(conversation, SessionKind.CHAT, channel);
        PendingToolCall call = approvals.pending(sessionId).stream()
                .filter(PendingToolCall::awaitsDecision)
                .filter(pending -> shortId(pending.key()).equals(id))
                .findFirst()
                .orElse(null);
        if (call == null) {
            return Optional.of(Reply.of(NO_PENDING));
        }
        Collected collected = new Collected();
        try {
            agent.decide(conversation, sessionId, call.key(), approve ? ToolDecision.ALLOW_ONCE : ToolDecision.DENY_ONCE,
                    false, collected::accept);
        } catch (IllegalArgumentException e) {
            // Decided meanwhile, from the web chat for instance
            return Optional.of(Reply.of(NO_PENDING));
        }
        return Optional.of(collected.reply(format));
    }

    /** The id a channel names a waiting call by: the first 6 hex digits of its key's SHA-256. */
    public static String shortId(String toolCallKey) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(toolCallKey.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash).substring(0, 6);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }

    /**
     * The request for one waiting call, within the format's limit after escaping. When a value or
     * the message had to be cut, it says so and offers only the deny command.
     */
    public static String request(PendingToolCall call, Format format) {
        String id = shortId(call.key());
        String header = "JavaClaw wants to run " + clean(call.name());
        List<String> lines = new ArrayList<>();
        boolean cut = false;
        for (Map.Entry<String, String> argument : arguments(call.arguments())) {
            String value = clean(argument.getValue());
            if (value.length() > VALUE_LIMIT) {
                value = value.substring(0, VALUE_LIMIT) + "…";
                cut = true;
            }
            lines.add("  " + clean(argument.getKey()) + ": " + value);
        }
        String full = String.join("\n", join(header, lines, "/approve_" + id + "   /deny_" + id));
        if (!cut && format.escape().apply(full).length() <= format.limit()) {
            return format.escape().apply(full);
        }
        String footer = NOT_IN_FULL + "\n/deny_" + id;
        List<String> shown = new ArrayList<>();
        for (String line : lines) {
            List<String> more = new ArrayList<>(shown);
            more.add(line);
            if (escapedLength(join(header, more, footer), format) > format.limit()) {
                break;
            }
            shown = more;
        }
        String message = format.escape().apply(String.join("\n", join(header, shown, footer)));
        if (message.length() > format.limit()) {
            // Even the header is too long: keep the end, which has the deny command
            message = message.substring(message.length() - format.limit());
        }
        return message;
    }

    private static int escapedLength(List<String> lines, Format format) {
        return format.escape().apply(String.join("\n", lines)).length();
    }

    private static List<String> join(String header, List<String> lines, String footer) {
        List<String> all = new ArrayList<>();
        all.add(header);
        all.addAll(lines);
        all.add(footer);
        return all;
    }

    /** The arguments as name and value: an object's fields, or the whole input when it is not one. */
    private static List<Map.Entry<String, String>> arguments(String arguments) {
        if (arguments == null || arguments.isBlank()) {
            return List.of();
        }
        try {
            JsonNode node = JSON.readTree(arguments);
            if (node.isObject()) {
                List<Map.Entry<String, String>> fields = new ArrayList<>();
                node.properties().forEach(field -> fields.add(Map.entry(field.getKey(),
                        field.getValue().isString() ? field.getValue().asString() : field.getValue().toString())));
                return fields;
            }
        } catch (RuntimeException e) {
            // Not JSON: shown as it is
        }
        return List.of(Map.entry("input", arguments));
    }

    /** The text without control characters and characters that reorder or hide text. */
    static String clean(String text) {
        return text == null ? "" : UNSAFE.matcher(text).replaceAll("");
    }

    private static boolean isForThisBot(String addressee, Supplier<String> botName) {
        if (addressee == null) {
            return true;
        }
        String name = botName.get();
        return name != null && addressee.equalsIgnoreCase(name.startsWith("@") ? name.substring(1) : name);
    }

    /** The events of one answer, collected into a reply. */
    private static final class Collected {

        private final StringBuilder answer = new StringBuilder();
        private final List<PendingToolCall> waiting = new ArrayList<>();
        private boolean decidedWithoutResuming;
        private String failure;

        void accept(AgentEvent event) {
            switch (event) {
                case AgentEvent.Token token -> answer.append(token.text());
                case AgentEvent.AwaitingApproval awaiting -> waiting.addAll(awaiting.calls().stream()
                        .filter(PendingToolCall::awaitsDecision)
                        .toList());
                case AgentEvent.Decided decided -> decidedWithoutResuming = !decided.resumes();
                case AgentEvent.Failed failed -> failure = failed.message();
                default -> { }
            }
        }

        Reply reply(Format format) {
            if (failure != null) {
                throw new IllegalStateException(failure);
            }
            String text = answer.toString().strip();
            if (text.isEmpty() && decidedWithoutResuming) {
                text = "Noted. Other tool calls still wait for your decision.";
            }
            return new Reply(text, waiting.stream().map(call -> request(call, format)).toList());
        }
    }
}
