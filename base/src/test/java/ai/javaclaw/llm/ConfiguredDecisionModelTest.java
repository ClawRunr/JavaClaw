package ai.javaclaw.llm;

import ai.javaclaw.llm.LlmProviderProperties.ProviderConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.ai.decision.DecisionModel;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import java.util.List;
import java.util.Map;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

@ExtendWith(OutputCaptureExtension.class)
class ConfiguredDecisionModelTest {

    private final DecisionModel model = mock(DecisionModel.class);

    @Test
    void bindsTheDecisionBlock() {
        LlmProviderProperties properties = new Binder(new MapConfigurationPropertySource(Map.of(
                "agent.llm.decision.provider", "ollama",
                "agent.llm.decision.base-url", "http://host:11434",
                "agent.llm.decision.api-key", "secret",
                "agent.llm.decision.model", "d1-omni:2b")))
                .bind("agent.llm", LlmProviderProperties.class).get();

        assertThat(properties.getDecision())
                .extracting(ProviderConfig::getProvider, ProviderConfig::getBaseUrl,
                        ProviderConfig::getApiKey, ProviderConfig::getModel)
                .containsExactly("ollama", "http://host:11434", "secret", "d1-omni:2b");
    }

    @Test
    void isAbsentWhenNotConfigured() {
        assertThat(configured(null, config -> model).get()).isEmpty();
    }

    @Test
    void usesTheFactoryOfTheProviderIgnoringCaseAndSpaces() {
        assertThat(configured(config(" TeSt ", null), config -> model).get()).containsSame(model);
    }

    @Test
    void isAbsentWithoutAProvider(CapturedOutput output) {
        assertThat(configured(config(null, null), config -> model).get()).isEmpty();
        assertThat(output).contains("has no 'provider'");
    }

    @Test
    void isAbsentForAnUnknownProvider(CapturedOutput output) {
        assertThat(configured(config("olama", null), config -> model).get()).isEmpty();
        assertThat(output).contains("No decision model provider 'olama'");
    }

    @Test
    void isAbsentWhenTheFactoryFailsAndKeepsTheApiKeyOutOfTheLog(CapturedOutput output) {
        ConfiguredDecisionModel configured = configured(config("test", "sk-secret"), config -> {
            throw new IllegalArgumentException("bad key sk-secret");
        });

        assertThat(configured.get()).isEmpty();
        assertThat(output).contains("bad key ***").doesNotContain("sk-secret");
    }

    private static ProviderConfig config(String provider, String apiKey) {
        return new ProviderConfig(provider, null, apiKey, null);
    }

    private static ConfiguredDecisionModel configured(ProviderConfig config,
                                                      Function<ProviderConfig, DecisionModel> factory) {
        LlmProviderProperties properties = new LlmProviderProperties();
        properties.setDecision(config);
        return new ConfiguredDecisionModel(List.of(new DecisionModelFactory() {
            @Override
            public boolean supports(String providerType) {
                return "test".equals(providerType);
            }

            @Override
            public DecisionModel create(ProviderConfig config) {
                return factory.apply(config);
            }
        }), properties);
    }
}
