package ai.javaclaw.configuration;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.context.ApplicationEventPublisher;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class ConfigurationManagerTest {

    @TempDir
    Path home;

    private final List<Object> publishedEvents = new ArrayList<>();
    private final ApplicationEventPublisher eventPublisher = publishedEvents::add;

    private ConfigurationManager managerIn(Path home) {
        return new ConfigurationManager(home.toString(), eventPublisher);
    }

    @Test
    void readsApplicationYamlInTheHome() throws IOException {
        Files.writeString(home.resolve("application.yaml"), "marker: here\n");

        assertThat(managerIn(home).readApplicationYaml()).containsEntry("marker", "here");
    }

    // -----------------------------------------------------------------------
    // Writing goes to the same place reading does
    // -----------------------------------------------------------------------

    @Test
    void writesApplicationYamlInTheHome() throws IOException {
        ConfigurationManager manager = managerIn(home);

        manager.updateProperty("agent.onboarding.completed", true);

        Path written = home.resolve("application.yaml");
        assertThat(written).exists();
        assertThat(Files.readString(written)).contains("completed: true");
    }

    @Test
    void writesNestedKeysWithoutDiscardingSiblings() throws IOException {
        ConfigurationManager manager = managerIn(home);

        manager.updateProperty("spring.ai.model.chat", "ollama");
        manager.updateProperty("spring.ai.ollama.chat.options.model", "gemma4:12b");

        Map<String, Object> reloaded = manager.readApplicationYaml();
        assertThat(reloaded).containsKey("spring");
        String written = Files.readString(home.resolve("application.yaml"));
        assertThat(written).contains("chat: ollama").contains("model: gemma4:12b");
    }

    @Test
    void updatesSeveralPropertiesInASingleWrite() throws IOException {
        ConfigurationManager manager = managerIn(home);

        manager.updateProperties(Map.of("agent.onboarding.completed", true, "spring.ai.model.chat", "ollama"));

        String written = Files.readString(home.resolve("application.yaml"));
        assertThat(written).contains("completed: true").contains("chat: ollama");
        assertThat(publishedEvents).hasSize(1);
    }

    @Test
    void aNullValueRemovesTheKeyInTheSameWrite() throws IOException {
        ConfigurationManager manager = managerIn(home);
        manager.updateProperties(Map.of("agent.llm.providers.default.base-url", "https://proxy.example.com",
                "agent.llm.providers.default.model", "gpt-5.4"));
        publishedEvents.clear();

        Map<String, Object> props = new java.util.LinkedHashMap<>();
        props.put("agent.llm.providers.default.provider", "claude-code");
        props.put("agent.llm.providers.default.base-url", null);
        manager.updateProperties(props);

        String written = Files.readString(home.resolve("application.yaml"));
        assertThat(written).contains("provider: claude-code").contains("model: gpt-5.4").doesNotContain("base-url");
        assertThat(publishedEvents).hasSize(1);
    }

    @Test
    void publishesAConfigurationChangedEventOnEveryWrite() throws IOException {
        ConfigurationManager manager = managerIn(home);

        manager.updateProperty("agent.onboarding.completed", true);

        assertThat(publishedEvents).hasSize(1).allSatisfy(event ->
                assertThat(event).isInstanceOf(ConfigurationChangedEvent.class));
    }

    // -----------------------------------------------------------------------
    // First run, before any settings have been written
    // -----------------------------------------------------------------------

    @Test
    void startsEmptyAndCreatesTheHomeOnTheFirstWrite() throws IOException {
        ConfigurationManager manager = managerIn(home.resolve("new"));

        assertThat(manager.readApplicationYaml()).isEmpty();
        manager.updateProperty("agent.onboarding.completed", true);

        assertThat(home.resolve("new/application.yaml")).exists();
    }
}
