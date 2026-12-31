package ai.javaclaw.llm;

import ai.javaclaw.llm.LlmProviderProperties.ProviderConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.decision.DecisionModel;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * The decision model of {@code agent.llm.decision}, for features that ask typed yes/no, choice or
 * score questions. It is optional: without the block, or with one no model can be built from, there
 * is none, and a feature must then behave as it does when the answer is unclear. Built once per
 * context; configuration changes take effect via a full application restart.
 */
@Component
public class ConfiguredDecisionModel {

    private static final Logger log = LoggerFactory.getLogger(ConfiguredDecisionModel.class);

    private final DecisionModel model;

    public ConfiguredDecisionModel(List<DecisionModelFactory> factories, LlmProviderProperties properties) {
        this.model = build(factories, properties.getDecision());
    }

    public Optional<DecisionModel> get() {
        return Optional.ofNullable(model);
    }

    private static DecisionModel build(List<DecisionModelFactory> factories, ProviderConfig config) {
        if (config == null) {
            return null;
        }
        if (!StringUtils.hasText(config.getProvider())) {
            log.warn("agent.llm.decision has no 'provider'; running without a decision model");
            return null;
        }
        String type = config.getProvider().trim().toLowerCase(Locale.ROOT);
        Optional<DecisionModelFactory> factory = factories.stream()
                .filter(candidate -> candidate.supports(type))
                .findFirst();
        if (factory.isEmpty()) {
            log.warn("No decision model provider '{}' is available; running without a decision model", type);
            return null;
        }
        try {
            DecisionModel model = factory.get().create(config);
            log.info("Decision model provider: {}", type);
            return model;
        } catch (RuntimeException e) {
            log.warn("Failed to build the decision model of provider '{}'; running without one: {}",
                    type, withoutApiKey(String.valueOf(e.getMessage()), config.getApiKey()));
            return null;
        }
    }

    private static String withoutApiKey(String message, String apiKey) {
        return StringUtils.hasText(apiKey) ? message.replace(apiKey, "***") : message;
    }
}
