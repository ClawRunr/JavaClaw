package ai.javaclaw.llm;

import org.springframework.ai.decision.DecisionModel;

/**
 * SPI implemented by each provider module to build a {@link DecisionModel} from the
 * {@code agent.llm.decision} block, the decision-model counterpart of {@link ChatModelFactory}.
 * <p>
 * Implementations are auto-discovered Spring beans.
 */
public interface DecisionModelFactory {

    /**
     * @return whether this factory can build a model for the given provider type (e.g. {@code "ollama"}).
     */
    boolean supports(String providerType);

    /**
     * Builds a (lazily-connecting) {@link DecisionModel}. Construction must not perform any network
     * I/O — connectivity problems surface only when the model is actually called.
     */
    DecisionModel create(LlmProviderProperties.ProviderConfig config);
}
