package ai.javaclaw;

import ai.javaclaw.utils.NamedThreadFactory;

import java.time.Duration;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Collapses a burst of restart requests into one restart, run on a single thread. In JavaClaw the restart is
 * an exit with {@link JavaClawApplication#RESTART_EXIT_CODE}, after which a new process starts.
 * <p>
 * Each request cancels the pending restart and schedules a new one after {@code delay}. The single thread
 * means two restarts never overlap. A request that arrives while a restart runs cannot cancel it, so it
 * leads to exactly one more restart afterwards.
 */
final class RestartDebouncer {

    private final Duration delay;
    private final Runnable restart;
    private final ScheduledThreadPoolExecutor executor;
    private ScheduledFuture<?> pending;

    RestartDebouncer(Duration delay, Runnable restart) {
        this.delay = delay;
        this.restart = restart;
        this.executor = new ScheduledThreadPoolExecutor(1,
                new NamedThreadFactory("javaclaw-restart", false));
        this.executor.setRemoveOnCancelPolicy(true);
        // Let the thread end when idle, so it never keeps the JVM alive on its own
        this.executor.setKeepAliveTime(1, TimeUnit.SECONDS);
        this.executor.allowCoreThreadTimeOut(true);
    }

    synchronized void requestRestart() {
        if (pending != null) {
            pending.cancel(false);
        }
        pending = executor.schedule(restart, delay.toMillis(), TimeUnit.MILLISECONDS);
    }
}
