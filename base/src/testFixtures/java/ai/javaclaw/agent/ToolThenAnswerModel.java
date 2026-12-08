package ai.javaclaw.agent;

import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import reactor.core.publisher.Flux;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A model that asks for one tool whenever the conversation ends with the user's text, and
 * otherwise answers with what the tool said, as JSON ({@code {"text": "Tool said: ..."}}) so the
 * answer also reads as an entity. Each call gets a new id, {@code call-1}, {@code call-2}, ...
 */
public final class ToolThenAnswerModel implements ChatModel {

    private final String tool;
    private final String arguments;
    private final AtomicInteger calls = new AtomicInteger();

    /** Every prompt the model was sent, in order. */
    public final List<Prompt> prompts = new CopyOnWriteArrayList<>();

    public ToolThenAnswerModel(String tool, String arguments) {
        this.tool = tool;
        this.arguments = arguments;
    }

    /** The answer for what the tool said. */
    public static String answerFor(String toolSaid) {
        return "{\"text\":\"Tool said: " + toolSaid.replace("\\", "\\\\").replace("\"", "\\\"") + "\"}";
    }

    @Override
    public ChatResponse call(Prompt prompt) {
        prompts.add(prompt);
        List<Message> messages = prompt.getInstructions();
        if (messages.getLast() instanceof ToolResponseMessage results) {
            return new ChatResponse(List.of(new Generation(new AssistantMessage(
                    answerFor(results.getResponses().getFirst().responseData())))));
        }
        AssistantMessage toolCall = AssistantMessage.builder()
                .content("")
                .toolCalls(List.of(new AssistantMessage.ToolCall("call-" + calls.incrementAndGet(), "function", tool, arguments)))
                .build();
        return new ChatResponse(List.of(new Generation(toolCall)));
    }

    @Override
    public Flux<ChatResponse> stream(Prompt prompt) {
        return Flux.just(call(prompt));
    }

    @Override
    public ChatOptions getOptions() {
        return ToolCallingChatOptions.builder().build();
    }

    /** The result of {@code toolCallId} as the model was last sent it, or null if it never was. */
    public String resultSeen(String toolCallId) {
        for (Prompt prompt : prompts.reversed()) {
            for (Message message : prompt.getInstructions()) {
                if (message instanceof ToolResponseMessage results) {
                    for (ToolResponseMessage.ToolResponse response : results.getResponses()) {
                        if (response.id().equals(toolCallId)) {
                            return response.responseData();
                        }
                    }
                }
            }
        }
        return null;
    }
}
