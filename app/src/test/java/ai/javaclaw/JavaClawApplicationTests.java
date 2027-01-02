package ai.javaclaw;

import ai.javaclaw.agent.ChatSessions;
import ai.javaclaw.agent.ConversationKey;
import org.junit.jupiter.api.Test;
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
 * Starts the whole application on a new, empty home directory.
 */
@SpringBootTest
class JavaClawApplicationTests {

    private static final Path HOME = newHome();

    @DynamicPropertySource
    static void isolate(DynamicPropertyRegistry registry) {
        registry.add("javaclaw.home", HOME::toString);
        registry.add("jobrunr.dashboard.enabled", () -> "false");
    }

    @Autowired
    ApplicationContext context;

    /** Flyway refuses a database that already has tables, so this only starts if it runs before JobRunr. */
    @Test
    void startsInAnEmptyHomeWithEverythingInOneDatabase() {
        assertThat(context.getBean(ChatSessions.class).list(ConversationKey.web())).isEmpty();
        assertThat(context.getBean(ChatSessions.class).otherConversations(ConversationKey.web())).isEmpty();
        assertThat(HOME.resolve("data/app.mv.db")).isRegularFile();
        assertThat(HOME.resolve("workspace/AGENT.md")).isRegularFile();

        assertThat(context.getBeansOfType(DataSource.class)).hasSize(1);
        JdbcTemplate database = new JdbcTemplate(context.getBean(DataSource.class));
        assertThat(tables(database, "JOBRUNR_%")).isPositive();
        assertThat(tables(database, "AI_SESSION%")).isEqualTo(3);
        assertThat(tables(database, "TOOL_GRANT")).isEqualTo(1);
        assertThat(database.queryForList("SELECT \"script\" FROM \"flyway_schema_history\" WHERE \"version\" IS NOT NULL", String.class))
                .containsExactly("V1__sessions.sql");
    }

    private static int tables(JdbcTemplate database, String namePattern) {
        return database.queryForObject("SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES WHERE UPPER(TABLE_NAME) LIKE ?",
                Integer.class, namePattern);
    }

    private static Path newHome() {
        try {
            return Files.createTempDirectory("javaclaw-home");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
