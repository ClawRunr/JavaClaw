package ai.javaclaw.providers.ollama;

import ai.javaclaw.llm.LlmProviderProperties.ProviderConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.ai.decision.DecisionModel;
import org.springframework.ai.decision.question.YesNoQuestion;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** Asks a real local Ollama one question; skipped when the server or the model is missing. */
@EnabledIf(value = "modelIsPulled", disabledReason = "needs a local Ollama with d1-omni:600m")
class OllamaDecisionModelLiveTest {

    private static final String MODEL = "d1-omni:600m";

    @Test
    void answersAYesNoQuestion() {
        DecisionModel model = new OllamaDecisionModelFactory().create(new ProviderConfig("ollama", null, null, MODEL));

        double probability = model.call("The production server is down and customers cannot log in.",
                        Map.of("urgent", YesNoQuestion.of("Is this urgent?")))
                .getYesNo("urgent")
                .getProbability();

        assertThat(probability).isGreaterThan(0.5);
    }

    static boolean modelIsPulled() {
        try (HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1)).build()) {
            HttpRequest request = HttpRequest.newBuilder(URI.create(OllamaChatModelFactory.DEFAULT_BASE_URL + "/api/tags"))
                    .timeout(Duration.ofSeconds(2))
                    .build();
            return client.send(request, HttpResponse.BodyHandlers.ofString()).body().contains("\"" + MODEL + "\"");
        } catch (Exception e) {
            return false;
        }
    }
}
