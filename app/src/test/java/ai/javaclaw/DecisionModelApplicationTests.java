package ai.javaclaw;

import ai.javaclaw.llm.ConfiguredDecisionModel;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import static org.assertj.core.api.Assertions.assertThat;

/** The application with {@code agent.llm.decision} configured; nothing needs to answer it. */
@SpringBootTest(properties = {
        "agent.llm.decision.provider=ollama",
        "spring.datasource.url=jdbc:h2:mem:javaclaw-decision-model-test",
        "jobrunr.dashboard.enabled=false"
})
class DecisionModelApplicationTests {

    @DynamicPropertySource
    static void workspace(DynamicPropertyRegistry registry) {
        registry.add("agent.workspace", () -> JavaClawApplicationTests.WORKSPACE.toUri().toString());
    }

    @Autowired
    ConfiguredDecisionModel decisionModel;

    @Test
    void buildsTheConfiguredModel() {
        // app compiles against no provider library, so the type is checked by name
        assertThat(decisionModel.get()).get()
                .extracting(model -> model.getClass().getSimpleName())
                .isEqualTo("OllamaDecisionModel");
    }
}
