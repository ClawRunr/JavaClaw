import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/**
 * Stands in for JavaClaw in LauncherScriptTest: run number n (counted in the file args[0]) exits with args[n].
 * Each run writes the JAVACLAW_SUPERVISED it was given as one line.
 */
public class ExitCodes {

    public static void main(String[] args) throws Exception {
        Path runs = Path.of(args[0]);
        Files.writeString(runs, System.getenv("JAVACLAW_SUPERVISED") + "\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        int run = Files.readAllLines(runs).size();
        System.exit(Integer.parseInt(args[run]));
    }
}
