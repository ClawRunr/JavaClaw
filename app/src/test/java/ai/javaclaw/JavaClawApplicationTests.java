package ai.javaclaw;

import ai.javaclaw.agent.ChatSessions;
import ai.javaclaw.agent.ConversationKey;
import ai.javaclaw.llm.ConfiguredDecisionModel;
import org.junit.jupiter.api.Test;
import org.springframework.ai.decision.DecisionModel;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import javax.sql.DataSource;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Starts the whole application on a new workspace, whose database does not exist yet.
 */
@SpringBootTest
class JavaClawApplicationTests {

    static final Path WORKSPACE = workspace();

    @DynamicPropertySource
    static void isolate(DynamicPropertyRegistry registry) {
        registry.add("agent.workspace", () -> WORKSPACE.toUri().toString());
        registry.add("spring.datasource.url", () -> "jdbc:h2:file:" + WORKSPACE.resolve("app"));
        registry.add("jobrunr.dashboard.enabled", () -> "false");
    }

    @Autowired
    ApplicationContext context;

    /** Flyway refuses a database that already has tables, so this only starts if it runs before JobRunr. */
    @Test
    void startsOnAnEmptyWorkspaceWithEverythingInOneDatabase() {
        assertThat(context.getBean(ChatSessions.class).list(ConversationKey.web())).isEmpty();
        assertThat(context.getBean(ChatSessions.class).otherConversations(ConversationKey.web())).isEmpty();
        assertThat(WORKSPACE.resolve("app.mv.db")).isRegularFile();

        assertThat(context.getBeansOfType(DataSource.class)).hasSize(1);
        JdbcTemplate database = new JdbcTemplate(context.getBean(DataSource.class));
        assertThat(tables(database, "JOBRUNR_%")).isPositive();
        assertThat(tables(database, "AI_SESSION%")).isEqualTo(3);
        assertThat(tables(database, "TOOL_GRANT")).isEqualTo(1);
        assertThat(database.queryForList("SELECT \"script\" FROM \"flyway_schema_history\" WHERE \"version\" IS NOT NULL", String.class))
                .containsExactly("V1__sessions.sql");
    }

    @Test
    void hasNoDecisionModelUnlessConfigured() {
        assertThat(context.getBean(ConfiguredDecisionModel.class).get()).isEmpty();
        assertThat(context.getBeansOfType(DecisionModel.class)).isEmpty();
    }

    private static int tables(JdbcTemplate database, String namePattern) {
        return database.queryForObject("SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES WHERE UPPER(TABLE_NAME) LIKE ?",
                Integer.class, namePattern);
    }

    private static Path workspace() {
        try {
            Path workspace = Files.createTempDirectory("javaclaw-workspace");
            Files.writeString(workspace.resolve("AGENT.md"), "You are a test assistant.");
            Files.writeString(workspace.resolve("INFO.md"), "");
            // The skills tool refuses to start without at least one skill
            Path skill = Files.createDirectories(workspace.resolve("skills/greeting"));
            Files.writeString(skill.resolve("SKILL.md"), """
                    ---
                    name: greeting
                    description: Greets the user.
                    ---
                    Say hello.
                    """);
            return workspace;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
