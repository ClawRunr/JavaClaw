package ai.javaclaw.agent;

import ai.javaclaw.ApprovingAgents;
import ai.javaclaw.agent.session.SessionStoreConfiguration;
import org.springaicommunity.session.turn.TurnService;
import org.springframework.ai.session.DefaultSessionService;
import org.springframework.ai.session.SessionService;
import org.springframework.ai.session.jdbc.JdbcSessionRepository;

import javax.sql.DataSource;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

/**
 * The session store as the application builds it — Spring AI's JDBC repository with JavaClaw's
 * indexed attributes — on an in-memory H2 database of its own, and {@link ChatSessions}, the turns and
 * the tool approvals on top.
 */
final class TestSessionStore {

    final JdbcSessionRepository repository;
    final SessionService service;
    final TickingClock clock = new TickingClock();
    final ChatSessions chatSessions;
    final TurnService turns;
    final ToolGrants grants;
    final ToolApprovals toolApprovals;
    final SessionTurns sessionTurns;

    TestSessionStore() {
        DataSource database = ApprovingAgents.database();
        repository = JdbcSessionRepository.builder()
                .dataSource(database)
                .indexedAttributes(SessionStoreConfiguration.INDEXED_ATTRIBUTES)
                .build();
        service = DefaultSessionService.builder().sessionRepository(repository).build();
        chatSessions = new ChatSessions(service, repository, clock);
        turns = new TurnService(service);
        grants = new ToolGrants(database);
        toolApprovals = new ToolApprovals(service, turns, grants);
        sessionTurns = new SessionTurns(turns);
    }

    /**
     * A clock at least one second later on every reading, so every change happens at its own time.
     * Spring AI stamps sessions and events with the system clock, so it never falls behind that.
     */
    static final class TickingClock extends Clock {

        private Instant last = Instant.EPOCH;

        @Override
        public synchronized Instant instant() {
            Instant now = Instant.now();
            last = now.isAfter(last.plus(Duration.ofSeconds(1))) ? now : last.plus(Duration.ofSeconds(1));
            return last;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }
    }
}
