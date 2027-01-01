package ai.javaclaw;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.Environment;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Where JavaClaw keeps its data, and the default workspace files it puts there.
 */
class JavaClawHomeTest {

    private static final Path REPOSITORY_WORKSPACE = Path.of("../workspace");

    @TempDir
    Path directory;

    private Path home;

    @BeforeEach
    void chooseHome() {
        home = directory.resolve("my home"); // does not exist yet
    }

    @Test
    void everythingIsInTheHome() throws IOException {
        Files.createDirectories(home);
        Files.writeString(home.resolve("application.yaml"), "agent.onboarding.completed: true");

        try (ConfigurableApplicationContext context = start()) {
            Environment environment = context.getEnvironment();
            assertThat(environment.getProperty("agent.onboarding.completed")).isEqualTo("true");
            assertThat(environment.getProperty("agent.workspace")).isEqualTo("file:" + home + "/workspace/");
            assertThat(environment.getProperty("spring.datasource.url")).startsWith("jdbc:h2:file:" + home + "/data/app;");
        }
    }

    @Test
    void theFirstStartCopiesTheDefaultWorkspaceFiles() throws IOException {
        start().close();

        for (String file : new String[]{"AGENT.md", "INFO.md", "skills/skill-creator/SKILL.md"}) {
            assertThat(home.resolve("workspace").resolve(file)).hasSameTextualContentAs(REPOSITORY_WORKSPACE.resolve(file));
        }
    }

    @Test
    void aSecondStartOverwritesAndRestoresNothing() throws IOException {
        start().close();
        Path agentMd = home.resolve("workspace/AGENT.md");
        Path skill = home.resolve("workspace/skills/skill-creator/SKILL.md");
        Files.writeString(agentMd, "Mine");
        Files.delete(skill);

        start().close();

        assertThat(agentMd).hasContent("Mine");
        assertThat(skill).doesNotExist();
    }

    /** Starts only what copies the files, with the application's own application.yaml. */
    private ConfigurableApplicationContext start() {
        return new SpringApplicationBuilder(DefaultWorkspaceFiles.class).web(WebApplicationType.NONE)
                .run("--javaclaw.home=" + home);
    }
}
