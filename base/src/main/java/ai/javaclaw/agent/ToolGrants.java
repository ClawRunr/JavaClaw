package ai.javaclaw.agent;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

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
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The owner's "Always allow" and "Always deny" decisions: grants that decide every later call of a
 * tool, everywhere, without asking. Kept in the {@code tool_grant} table of the sessions database,
 * created on first use, so they survive a restart. A tool has at most one active grant: a new one
 * revokes the old, in the same transaction.
 *
 * <p>The active grants are also kept in memory, loaded once and updated after each grant or revoke
 * commits, so deciding a tool call ({@link #active(String)}) never reads the database. JavaClaw runs
 * as one process, and every change goes through here.
 */
public class ToolGrants {

    static final String SCHEMA = """
            CREATE TABLE IF NOT EXISTS tool_grant (
                id            VARCHAR(36)  PRIMARY KEY,
                tool          VARCHAR(255) NOT NULL,
                args_match    VARCHAR(1024),
                effect        VARCHAR(8)   NOT NULL,
                source        VARCHAR(32)  NOT NULL,
                created_at    TIMESTAMP    NOT NULL,
                expires_at    TIMESTAMP,
                revoked_at    TIMESTAMP,
                last_used_at  TIMESTAMP,
                use_count     INT          NOT NULL DEFAULT 0
            )""";

    /** What a grant does to a call of its tool. */
    public enum Effect {
        ALLOW("allow", "user-always"),
        DENY("deny", "user-never");

        private final String value;
        private final String source;

        Effect(String value, String source) {
            this.value = value;
            this.source = source;
        }

        public String value() {
            return value;
        }

        static Effect of(String value) {
            return value.equals(ALLOW.value) ? ALLOW : DENY;
        }
    }

    /**
     * An active grant: every call of {@code tool} is allowed or denied, whatever its arguments,
     * until it is revoked.
     *
     * @param lastUsedAt when it last decided a call; null before the first
     */
    public record Grant(String id, String tool, Effect effect, Instant createdAt, Instant lastUsedAt, int useCount) {}

    private final JdbcClient jdbc;
    private final TransactionTemplate transactions;
    private final Clock clock;

    /** The active grant of each tool that has one, as committed. */
    private final Map<String, Grant> activeByTool = new ConcurrentHashMap<>();

    /** Creates the table if it is missing, and loads the active grants. */
    public ToolGrants(DataSource dataSource) {
        this(dataSource, Clock.systemUTC());
    }

    ToolGrants(DataSource dataSource, Clock clock) {
        this.jdbc = JdbcClient.create(dataSource);
        this.transactions = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        this.clock = clock;
        jdbc.sql(SCHEMA).update();
        active().forEach(grant -> activeByTool.put(grant.tool(), grant));
    }

    /**
     * The tool's active grant, if it has one, from memory. Its {@link Grant#lastUsedAt()} and
     * {@link Grant#useCount()} are as they were when it was granted; {@link #active()} has them as
     * they are now.
     */
    public Optional<Grant> active(String tool) {
        return Optional.ofNullable(activeByTool.get(tool));
    }

    /** Every active grant, by tool, as the database has it now. */
    public List<Grant> active() {
        return jdbc.sql("SELECT * FROM tool_grant WHERE revoked_at IS NULL ORDER BY tool")
                .query(ToolGrants::grant)
                .list();
    }

    /**
     * Grants the tool the effect from now on; its earlier grant, if any, is revoked. Both happen in
     * one transaction: should either fail, the earlier grant stays as it was.
     */
    public synchronized Grant grant(String tool, Effect effect) {
        Instant now = now();
        String id = UUID.randomUUID().toString();
        Grant grant = transactions.execute(_ -> {
            jdbc.sql("UPDATE tool_grant SET revoked_at = ? WHERE tool = ? AND revoked_at IS NULL")
                    .params(Timestamp.from(now), tool)
                    .update();
            jdbc.sql("INSERT INTO tool_grant (id, tool, effect, source, created_at) VALUES (?, ?, ?, ?, ?)")
                    .params(id, tool, effect.value, effect.source, Timestamp.from(now))
                    .update();
            return new Grant(id, tool, effect, now, null, 0);
        });
        activeByTool.put(tool, grant);
        return grant;
    }

    /** The grant decided a call. */
    public void used(String id) {
        jdbc.sql("UPDATE tool_grant SET last_used_at = ?, use_count = use_count + 1 WHERE id = ?")
                .params(Timestamp.from(now()), id)
                .update();
    }

    /**
     * Revokes an active grant: its tool asks again from now on.
     *
     * @return whether there was an active grant of that id
     */
    public synchronized boolean revoke(String id) {
        boolean revoked = jdbc.sql("UPDATE tool_grant SET revoked_at = ? WHERE id = ? AND revoked_at IS NULL")
                .params(Timestamp.from(now()), id)
                .update() == 1;
        if (revoked) {
            activeByTool.values().removeIf(grant -> grant.id().equals(id));
        }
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
        Timestamp lastUsed = row.getTimestamp("last_used_at");
        return new Grant(row.getString("id"), row.getString("tool"), Effect.of(row.getString("effect")),
                row.getTimestamp("created_at").toInstant(), lastUsed == null ? null : lastUsed.toInstant(),
                row.getInt("use_count"));
    }
}
