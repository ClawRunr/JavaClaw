package ai.javaclaw;

import ai.javaclaw.configuration.ConfigurationChangedEvent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.mock.env.MockEnvironment;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * After a configuration change JavaClaw exits so that its supervisor starts a new process with the new
 * configuration; without a supervisor it keeps running and says when the new settings apply. Like
 * {@link RestartDebouncerTest}, no test waits a fixed time for something not to happen.
 */
@ExtendWith(OutputCaptureExtension.class)
class JavaClawApplicationMonitorTest {

    private static final Duration DELAY = Duration.ofMillis(50);
    private static final Duration TIMEOUT = Duration.ofSeconds(10);
    private static final String APPLY_LATER = "the new settings apply after JavaClaw is started again";

    private final AtomicInteger phase = new AtomicInteger();
    private final List<Integer> exitPhases = new CopyOnWriteArrayList<>();

    @Test
    void supervisedABurstOfConfigurationChangesGivesExactlyOneExit() {
        JavaClawApplication.JavaClawApplicationMonitor monitor = monitor(true);

        for (int i = 0; i < 5; i++) {
            configurationChanged(monitor);
        }
        await().atMost(TIMEOUT).until(() -> exitPhases.size() == 1);

        // A marker change: a stray exit left over from the burst would run before the marker's exit
        phase.set(1);
        configurationChanged(monitor);
        await().atMost(TIMEOUT).until(() -> exitPhases.contains(1));

        assertThat(exitPhases).containsExactly(0, 1);
    }

    @Test
    void unsupervisedABurstOfConfigurationChangesDoesNotExitAndLogsOneLine(CapturedOutput output) {
        JavaClawApplication.JavaClawApplicationMonitor monitor = monitor(false);

        for (int i = 0; i < 5; i++) {
            configurationChanged(monitor);
        }
        // The line is what runs instead of the exit, so once it is there no exit can follow
        await().atMost(TIMEOUT).until(() -> output.getOut().contains(APPLY_LATER));

        assertThat(exitPhases).isEmpty();
        assertThat(output.getOut().split(APPLY_LATER, -1)).hasSize(2);
    }

    private JavaClawApplication.JavaClawApplicationMonitor monitor(boolean supervised) {
        return new JavaClawApplication.JavaClawApplicationMonitor(new MockEnvironment(), supervised,
                () -> exitPhases.add(phase.get()), DELAY);
    }

    private static void configurationChanged(JavaClawApplication.JavaClawApplicationMonitor monitor) {
        monitor.on(new ConfigurationChangedEvent(Map.of(), Set.of("agent.onboarding.completed")));
    }
}
