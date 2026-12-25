package ai.javaclaw.agent.session;

import ai.javaclaw.agent.ChatSessions;
import ai.javaclaw.agent.ToolGrants;
import org.springaicommunity.session.turn.TurnService;
import org.springframework.ai.session.SessionAttributes;
import org.springframework.ai.session.SessionService;
import org.springframework.ai.session.jdbc.JdbcSessionRepository;
import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import javax.sql.DataSource;
import java.util.Set;

/**
 * Session memory on Spring AI's JDBC session repository, in the application's database. Flyway
 * creates the tables ({@code db/migration}) before these beans read them. Spring AI's
 * auto-configuration builds the {@code SessionService} on the repository.
 */
@Configuration(proxyBeanMethods = false)
public class SessionStoreConfiguration {

    /**
     * The metadata attributes sessions are found by. SessionService cannot list all sessions; the
     * chat lists them by the agent name, and a conversation's sessions by their conversation key.
     */
    public static final Set<String> INDEXED_ATTRIBUTES =
            Set.of(SessionAttributes.AGENT_NAME, ChatSessions.CONVERSATION, ChatSessions.TITLE);

    /** The turns run in the sessions: running, parked on a question, or ended. */
    @Bean
    TurnService turnService(SessionService sessionService) {
        return new TurnService(sessionService);
    }

    /** The owner's "Always allow" and "Always deny" grants. */
    @Bean
    @DependsOnDatabaseInitialization
    ToolGrants toolGrants(DataSource dataSource) {
        return new ToolGrants(dataSource);
    }

    @Bean
    @DependsOnDatabaseInitialization
    JdbcSessionRepository sessionRepository(DataSource dataSource) {
        return JdbcSessionRepository.builder()
                .dataSource(dataSource)
                .indexedAttributes(INDEXED_ATTRIBUTES)
                .build();
    }
}
