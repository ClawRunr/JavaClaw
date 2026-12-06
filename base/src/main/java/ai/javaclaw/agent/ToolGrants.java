package ai.javaclaw.agent;

import org.springframework.jdbc.core.simple.JdbcClient;

import javax.sql.DataSource;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The owner's "Always allow" and "Always deny" decisions: grants that decide every later call of a
 * tool, everywhere, without asking. Kept in the {@code tool_grant} table of the sessions database,
 * created on first use, so they survive a restart. A tool has at most one grant: a new one
 * replaces the old.
 *
 * <p>The grants are also kept in memory, loaded once and updated after each grant or revoke, so
 * deciding a tool call ({@link #active(String)}) never reads the database. JavaClaw runs as one
 * process, and every change goes through here.
 */
public class ToolGrants {

    static final String SCHEMA = """
            CREATE TABLE IF NOT EXISTS tool_grant (
                tool        VARCHAR(255) PRIMARY KEY,
                effect      VARCHAR(8)   NOT NULL,
                created_at  TIMESTAMP    NOT NULL
            )""";

    /** What a grant does to a call of its tool. */
    public enum Effect {
        ALLOW("allow"),
        DENY("deny");

        private final String value;

        Effect(String value) {
            this.value = value;
        }

        public String value() {
            return value;
        }

        static Effect of(String value) {
            return value.equals(ALLOW.value) ? ALLOW : DENY;
        }
    }

    /** A grant: every call of {@code tool} is allowed or denied, whatever its arguments, until it is revoked. */
    public record Grant(String tool, Effect effect, Instant createdAt) {}

    private final JdbcClient jdbc;
    private final Clock clock;

    /** The grant of each tool that has one, as stored. */
    private final Map<String, Grant> byTool = new ConcurrentHashMap<>();

    /** Creates the table if it is missing, and loads the grants. */
    public ToolGrants(DataSource dataSource) {
        this(dataSource, Clock.systemUTC());
    }

    ToolGrants(DataSource dataSource, Clock clock) {
        this.jdbc = JdbcClient.create(dataSource);
        this.clock = clock;
        jdbc.sql(SCHEMA).update();
        active().forEach(grant -> byTool.put(grant.tool(), grant));
    }

    /** The tool's grant, if it has one, from memory. */
    public Optional<Grant> active(String tool) {
        return Optional.ofNullable(byTool.get(tool));
    }

    /** Every grant, by tool, as the database has it now. */
    public List<Grant> active() {
        return jdbc.sql("SELECT * FROM tool_grant ORDER BY tool")
                .query(ToolGrants::grant)
                .list();
    }

    /** Grants the tool the effect from now on, in place of its earlier grant, if any. */
    public synchronized Grant grant(String tool, Effect effect) {
        Grant grant = new Grant(tool, effect, now());
        jdbc.sql("MERGE INTO tool_grant (tool, effect, created_at) KEY (tool) VALUES (?, ?, ?)")
                .params(tool, effect.value, Timestamp.from(grant.createdAt()))
                .update();
        byTool.put(tool, grant);
        return grant;
    }

    /**
     * Revokes the tool's grant: it asks again from now on.
     *
     * @return whether the tool had a grant
     */
    public synchronized boolean revoke(String tool) {
        boolean revoked = jdbc.sql("DELETE FROM tool_grant WHERE tool = ?").params(tool).update() == 1;
        byTool.remove(tool);
        return revoked;
    }

    /**
     * The time to store, in milliseconds: the clock may have nanoseconds (Linux) and the TIMESTAMP
     * column keeps microseconds, so a finer time would read back different from what was returned.
     */
    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MILLIS);
    }

    private static Grant grant(ResultSet row, int rowNum) throws SQLException {
        return new Grant(row.getString("tool"), Effect.of(row.getString("effect")), row.getTimestamp("created_at").toInstant());
    }
}
