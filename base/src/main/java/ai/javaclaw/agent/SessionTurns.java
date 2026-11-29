package ai.javaclaw.agent;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springaicommunity.session.turn.TurnService;
import org.springaicommunity.session.turn.TurnStatus;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * Runs the agent's turns in a session, and frees a session from a turn left running by a crash or a
 * restart. JavaClaw runs as one process, so a turn the session log marks running while this process
 * runs none in it is left over; the turn advisor would refuse the next turn with
 * {@code TurnInProgressException} until someone interrupts it. A parked turn is not running and is
 * left alone.
 */
@Component
public class SessionTurns {

    private static final Logger log = LoggerFactory.getLogger(SessionTurns.class);

    private final TurnService turns;

    /** How many turns this process runs in each session, now. */
    private final Map<String, Integer> running = new ConcurrentHashMap<>();

    public SessionTurns(TurnService turns) {
        this.turns = turns;
    }

    /**
     * Runs a turn in the session. When it is the only one this process runs there, a turn the log
     * still marks running is left over and is interrupted first. A second turn at the same time in
     * the same session is left to the turn advisor, which refuses it.
     */
    public <T> T run(String sessionId, Supplier<T> turn) {
        // Counted atomically per session, so a concurrent turn cannot start before the check is done
        running.compute(sessionId, (id, count) -> {
            if (count == null) {
                interruptLeftOver(id);
                return 1;
            }
            return count + 1;
        });
        try {
            return turn.get();
        } finally {
            running.computeIfPresent(sessionId, (_, count) -> count == 1 ? null : count - 1);
        }
    }

    /** Runs a turn in the session, as {@link #run(String, Supplier)}. */
    public void run(String sessionId, Runnable turn) {
        run(sessionId, () -> {
            turn.run();
            return null;
        });
    }

    private void interruptLeftOver(String sessionId) {
        TurnStatus status = turns.status(sessionId);
        if (status.isRunning()) {
            log.warn("Session {} has a turn left running by an earlier run (run {}); interrupting it", sessionId, status.runId());
            turns.interrupt(sessionId, "Left running by an earlier run of JavaClaw");
        }
    }
}
