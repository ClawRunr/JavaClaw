package ai.javaclaw.providers.ollama;

import ai.javaclaw.llm.DecisionModelFactory;
import ai.javaclaw.llm.LlmProviderProperties.ProviderConfig;
import org.springframework.ai.decision.DecisionModel;
import org.springframework.ai.ollama.OllamaDecisionModel;
import org.springframework.ai.ollama.api.OllamaApi;
import org.springframework.ai.ollama.decision.OllamaDecisionOptions;
import org.springframework.ai.systemone.api.SystemOneClient;
import org.springframework.ai.systemone.api.SystemOneRetryUtils;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.time.Duration;

/**
 * Builds {@link OllamaDecisionModel} for the {@code ollama} decision provider. The model must have
 * Ollama's {@code decision} capability and already be pulled.
 */
@Component
public class OllamaDecisionModelFactory implements DecisionModelFactory {

    /** Longer than the client's 10 seconds: a first call loads the model. */
    private static final Duration READ_TIMEOUT = Duration.ofSeconds(60);

    @Override
    public boolean supports(String providerType) {
        return "ollama".equals(providerType);
    }

    @Override
    public DecisionModel create(ProviderConfig config) {
        String baseUrl = StringUtils.hasText(config.getBaseUrl())
                ? config.getBaseUrl().trim()
                : OllamaChatModelFactory.DEFAULT_BASE_URL;
        SystemOneClient client = SystemOneClient.builder()
                .baseUrl(baseUrl)
                // Ollama ignores the key, but the client requires one
                .apiKey("ollama")
                .timeout(READ_TIMEOUT)
                .retryTemplate(SystemOneRetryUtils.noRetryTemplate())
                .build();

        OllamaDecisionOptions.Builder options = OllamaDecisionOptions.builder();
        if (StringUtils.hasText(config.getModel())) {
            options.model(config.getModel());
        }
        return OllamaDecisionModel.builder()
                .ollamaApi(OllamaApi.builder().baseUrl(baseUrl).build())
                .systemOneClient(client)
                .decisionOptions(options.build())
                .build();
    }
}
