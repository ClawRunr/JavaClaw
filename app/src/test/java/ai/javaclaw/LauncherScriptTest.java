package ai.javaclaw;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The launcher scripts start the command again when it exits with 75 and stop on any other exit code. The
 * command is a small Java program that exits with the given codes in turn and counts its runs.
 */
class LauncherScriptTest {

    private static final Path PROJECT_ROOT = Path.of("..").toAbsolutePath().normalize();
    private static final Path EXIT_CODES = Path.of("src/test/resources/launcher/ExitCodes.java").toAbsolutePath();

    @TempDir
    Path tempDir;

    @Test
    @DisabledOnOs(OS.WINDOWS)
    void theShellScriptStartsAgainOn75AndStopsOn0() throws Exception {
        assertThat(run(List.of("sh", PROJECT_ROOT.resolve("javaclaw.sh").toString()), "75", "75", "0")).isZero();
        assertThat(runs()).isEqualTo(3);
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    void theShellScriptStopsOnAnyOtherExitCodeAndPassesItOn() throws Exception {
        assertThat(run(List.of("sh", PROJECT_ROOT.resolve("javaclaw.sh").toString()), "3", "0")).isEqualTo(3);
        assertThat(runs()).isEqualTo(1);
    }

    @Test
    @EnabledOnOs(OS.WINDOWS)
    void theCmdScriptStartsAgainOn75AndStopsOn0() throws Exception {
        assertThat(run(List.of("cmd", "/c", PROJECT_ROOT.resolve("javaclaw.cmd").toString()), "75", "75", "0")).isZero();
        assertThat(runs()).isEqualTo(3);
    }

    @Test
    @EnabledOnOs(OS.WINDOWS)
    void theCmdScriptStopsOnAnyOtherExitCodeAndPassesItOn() throws Exception {
        assertThat(run(List.of("cmd", "/c", PROJECT_ROOT.resolve("javaclaw.cmd").toString()), "3", "0")).isEqualTo(3);
        assertThat(runs()).isEqualTo(1);
    }

    private int run(List<String> launcher, String... exitCodes) throws IOException, InterruptedException {
        List<String> command = new ArrayList<>(launcher);
        command.add(ProcessHandle.current().info().command().orElseThrow());
        command.add(EXIT_CODES.toString());
        command.add(tempDir.resolve("runs").toString());
        command.addAll(List.of(exitCodes));
        Process process = new ProcessBuilder(command).inheritIO().start();
        assertThat(process.waitFor(2, TimeUnit.MINUTES)).isTrue();
        return process.exitValue();
    }

    private long runs() throws IOException {
        List<String> runs = Files.readAllLines(tempDir.resolve("runs"));
        // Every run is told that the launcher starts it again
        assertThat(runs).containsOnly("true");
        return runs.size();
    }
}
