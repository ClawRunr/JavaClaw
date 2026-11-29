package ai.javaclaw.agent;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.ToolCallingAdvisor;
import org.springframework.ai.chat.client.advisor.api.CallAdvisor;
import org.springframework.ai.chat.client.advisor.api.CallAdvisorChain;
import org.springframework.ai.chat.client.advisor.api.StreamAdvisor;
import org.springframework.ai.chat.client.advisor.api.StreamAdvisorChain;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.session.advisor.SessionMemoryAdvisor;
import org.springframework.util.StringUtils;
import reactor.core.publisher.Flux;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.stream.Stream;

/**
 * Reports every tool the model calls, to the log and to an optional {@link AgentEvent} consumer.
 * <p>
 * {@link ToolCallingAdvisor} runs the tool loop and does not pass the assistant chunks that carry
 * tool calls on to the outbound stream, so nothing downstream — the agent included — can see them.
 * Ordering this advisor <em>inside</em> that loop (closer to the model) is what makes them visible.
 * </p>
 * <p>
 * Stateful, so build one per request.
 * </p>
 */
public class ToolCallObservingAdvisor implements CallAdvisor, StreamAdvisor {

    /**
     * Greater than {@link ToolCallingAdvisor#DEFAULT_ORDER}, i.e. inside the tool loop, and greater
     * than {@link SessionMemoryAdvisor#DEFAULT_ORDER}, i.e. inside the session memory too: a turn
     * resumed after the owner allowed a call starts with a request that only the memory advisor
     * fills in, with the result the resume stored.
     */
    public static final int ORDER = SessionMemoryAdvisor.DEFAULT_ORDER + 200;

    private static final Logger log = LoggerFactory.getLogger(ToolCallObservingAdvisor.class);

    private final String conversationId;
    private final Consumer<AgentEvent> events;
    /** Calls reported but not yet answered, so each result is reported once. */
    private final Set<String> pending = ConcurrentHashMap.newKeySet();

    /** @param events receives each call and result, so a UI can render them; may be a no-op. */
    public ToolCallObservingAdvisor(String conversationId, Consumer<AgentEvent> events) {
        this(conversationId, events, List.of());
    }

    /**
     * @param events  receives each call and result, so a UI can render them; may be a no-op.
     * @param calling the ids of calls reported before this request whose results it reports: the
     *                calls the owner allowed, which run when the turn resumes
     */
    public ToolCallObservingAdvisor(String conversationId, Consumer<AgentEvent> events, Collection<String> calling) {
        this.conversationId = conversationId;
        this.events = events;
        this.pending.addAll(calling);
    }

    @Override
    public Flux<ChatClientResponse> adviseStream(ChatClientRequest request, StreamAdvisorChain chain) {
        reportResults(request);
        // The bundled providers deliver each call whole, but nothing in the advisor contract
        // promises that. Report once the round ends — still before the loop runs the tools —
        // keeping the last arguments seen, so a provider that grows them chunk by chunk shows
        // the final ones rather than a fragment.
        Map<String, AssistantMessage.ToolCall> round = new LinkedHashMap<>();
        return chain.nextStream(request)
                .doOnNext(response -> toolCalls(response).forEach(call -> round.put(call.id(), call)))
                .doOnComplete(() -> round.values().forEach(this::reportCall));
    }

    @Override
    public ChatClientResponse adviseCall(ChatClientRequest request, CallAdvisorChain chain) {
        reportResults(request);
        ChatClientResponse response = chain.nextCall(request);
        toolCalls(response).forEach(this::reportCall);
        return response;
    }

    /** Calls ride on the responses coming back from the model, before the loop executes them. */
    private static Stream<AssistantMessage.ToolCall> toolCalls(ChatClientResponse response) {
        ChatResponse chatResponse = response.chatResponse();
        if (chatResponse == null) {
            return Stream.empty();
        }
        return chatResponse.getResults().stream()
                .flatMap(generation -> generation.getOutput().getToolCalls().stream())
                .filter(call -> StringUtils.hasText(call.id()) && StringUtils.hasText(call.name()));
    }

    private void reportCall(AssistantMessage.ToolCall call) {
        if (!pending.add(call.id())) {
            return;
        }
        log.info("Conversation {} calls tool {}", conversationId, call.name());
        // Arguments carry whatever the user typed and can be large — keep them off INFO.
        log.debug("Conversation {} tool {} arguments: {}", conversationId, call.name(), call.arguments());
        events.accept(new AgentEvent.ToolCall(call.id(), call.name(), call.arguments()));
    }

    /** Their results arrive as message history on the next round of the loop. */
    private void reportResults(ChatClientRequest request) {
        request.prompt().getInstructions().stream()
                .filter(ToolResponseMessage.class::isInstance)
                .map(ToolResponseMessage.class::cast)
                .flatMap(message -> message.getResponses().stream())
                .filter(result -> pending.remove(result.id()))
                .forEach(result -> {
                    log.info("Conversation {} finished tool {}", conversationId, result.name());
                    events.accept(new AgentEvent.ToolResult(result.id(), result.name(), result.responseData()));
                });
    }

    @Override
    public String getName() {
        return "toolCallObservingAdvisor";
    }

    @Override
    public int getOrder() {
        return ORDER;
    }
}
