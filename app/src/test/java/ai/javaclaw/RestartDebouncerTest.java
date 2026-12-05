package ai.javaclaw;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.awaitility.Awaitility.await;

/**
 * No test waits a fixed time for something not to happen. Each test ends with a marker request made in a new
 * "phase", and every restart records the phase it ran in. The debouncer runs restarts on one thread in trigger
 * order, so a stray restart left over from an earlier phase would run before the marker's restart and show up in
 * the recorded list.
 */
class RestartDebouncerTest {

    private static final Duration DELAY = Duration.ofMillis(50);
    private static final Duration TIMEOUT = Duration.ofSeconds(10);

    private final AtomicInteger phase = new AtomicInteger();
    private final List<Integer> restartPhases = new CopyOnWriteArrayList<>();

    @Test
    void aBurstOfRequestsGivesExactlyOneRestart() {
        RestartDebouncer debouncer = new RestartDebouncer(DELAY, () -> restartPhases.add(phase.get()));

        for (int i = 0; i < 5; i++) {
            debouncer.requestRestart();
        }
        await().atMost(TIMEOUT).until(() -> restartPhases.size() == 1);

        requestMarkerRestart(debouncer, 1);

        assertThat(restartPhases).containsExactly(0, 1);
    }

    @Test
    void theRestartWaitsForTheDelayAfterTheLastRequest() throws InterruptedException {
        CountDownLatch restarted = new CountDownLatch(1);
        long[] restartNanos = new long[1];
        long[] lastRequest = new long[1];
        RestartDebouncer debouncer = new RestartDebouncer(DELAY, () -> {
            restartNanos[0] = System.nanoTime();
            restarted.countDown();
        });

        for (int i = 0; i < 3; i++) {
            lastRequest[0] = System.nanoTime();
            debouncer.requestRestart();
        }

        assertThat(restarted.await(TIMEOUT.toSeconds(), TimeUnit.SECONDS)).isTrue();
        // A lower bound only: a slow machine makes the gap longer, never shorter
        assertThat(Duration.ofNanos(restartNanos[0] - lastRequest[0])).isGreaterThanOrEqualTo(DELAY);
    }

    @Test
    void requestsDuringARestartLeadToOneMoreRestartThatDoesNotOverlap() throws InterruptedException {
        AtomicInteger running = new AtomicInteger();
        AtomicInteger maxRunning = new AtomicInteger();
        CountDownLatch firstStarted = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        RestartDebouncer debouncer = new RestartDebouncer(DELAY, () -> {
            maxRunning.accumulateAndGet(running.incrementAndGet(), Math::max);
            restartPhases.add(phase.get());
            if (firstStarted.getCount() > 0) {
                firstStarted.countDown();
                awaitQuietly(releaseFirst);
            }
            running.decrementAndGet();
        });

        debouncer.requestRestart();
        assertThat(firstStarted.await(TIMEOUT.toSeconds(), TimeUnit.SECONDS)).isTrue();

        // The first restart is still running: these must neither overlap it nor be lost
        phase.set(1);
        debouncer.requestRestart();
        debouncer.requestRestart();
        debouncer.requestRestart();
        releaseFirst.countDown();
        await().atMost(TIMEOUT).until(() -> restartPhases.size() == 2);

        requestMarkerRestart(debouncer, 2);

        assertThat(restartPhases).containsExactly(0, 1, 2);
        assertThat(maxRunning).hasValue(1);
    }

    @Test
    void requestingARestartDoesNotBlockTheCaller() {
        CountDownLatch neverReleased = new CountDownLatch(1);
        RestartDebouncer debouncer = new RestartDebouncer(Duration.ZERO, () -> awaitQuietly(neverReleased));

        try {
            // The first restart occupies the restart thread; the caller must still return at once, every time
            assertTimeoutPreemptively(Duration.ofSeconds(5), () -> {
                debouncer.requestRestart();
                debouncer.requestRestart();
                debouncer.requestRestart();
            });
        } finally {
            neverReleased.countDown();
        }
    }

    private void requestMarkerRestart(RestartDebouncer debouncer, int markerPhase) {
        phase.set(markerPhase);
        debouncer.requestRestart();
        await().atMost(TIMEOUT).until(() -> restartPhases.contains(markerPhase));
    }

    private static void awaitQuietly(CountDownLatch latch) {
        try {
            latch.await(30, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
