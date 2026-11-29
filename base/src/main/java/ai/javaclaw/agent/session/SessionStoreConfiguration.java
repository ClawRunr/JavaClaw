package ai.javaclaw.agent.session;

import ai.javaclaw.agent.ChatSessions;
import ai.javaclaw.agent.ToolGrants;
import org.springaicommunity.session.turn.TurnService;
import org.springframework.ai.session.SessionAttributes;
import org.springframework.ai.session.SessionService;
import org.springframework.ai.session.jdbc.JdbcSessionRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.Resource;

import java.io.IOException;
import java.util.Set;

/**
 * Session memory on Spring AI's JDBC session repository, in an H2 database of its own at
 * {@code {agent.workspace}/data/sessions}. Spring AI's auto-configuration builds the
 * {@code SessionService} on it.
 */
@Configuration(proxyBeanMethods = false)
public class SessionStoreConfiguration {

    /**
     * The metadata attributes sessions are found by. SessionService cannot list all sessions; the
     * chat lists them by the agent name, and a conversation's sessions by their conversation key.
     */
    public static final Set<String> INDEXED_ATTRIBUTES =
            Set.of(SessionAttributes.AGENT_NAME, ChatSessions.CONVERSATION, ChatSessions.TITLE);

    @Bean(destroyMethod = "close")
    SessionDatabase sessionDatabase(@Value("${agent.workspace}") Resource workspace) throws IOException {
        return new SessionDatabase(workspace.getFilePath().resolve("data"));
    }

    /** The turns run in the sessions: running, parked on a question, or ended. */
    @Bean
    TurnService turnService(SessionService sessionService) {
        return new TurnService(sessionService);
    }

    /** The owner's "Always allow" and "Always deny" grants, in the sessions database. */
    @Bean
    ToolGrants toolGrants(SessionDatabase sessionDatabase) {
        return new ToolGrants(sessionDatabase.dataSource());
    }

    @Bean
    JdbcSessionRepository sessionRepository(SessionDatabase sessionDatabase) {
        return JdbcSessionRepository.builder()
                .dataSource(sessionDatabase.dataSource())
                .indexedAttributes(INDEXED_ATTRIBUTES)
                .build();
    }
}
